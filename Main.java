import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

// Bank branch model, variant 19: input variables, parameters of the study and the modes of the program
// (command-line arguments). The model of one working day is in BankModel, statistics in Stats and Anova.
public class Main {
    private static final int[] CASHIER_COUNTS = {5, 4, 3};
    private static final double[] ARRIVAL_INTERVALS = {1.00, 0.80, 1.25};
    private static final double[] SERVICE_TIMES = {4.5, 4.0, 5.0};
    private static final int DAYS = 20;
    private static final long FIRST_SEED = 41;
    private static final int TRACE_EVENTS = 40;

    // Section 6.2: tactical planning of the experiment.
    private static final int[] FACTOR_LEVELS = {5, 4, 3};      // levels of the factor N (table 6.1)
    private static final double EPS_SHARE = 0.05;             // required accuracy ε as a share of the mean (section 3.5)
    private static final double BETA = 0.95;                  // confidence level β
    private static final int PILOT_RUNS = 20;
    // The seed generator of level N starts from PILOT_SEED + N (pilot) or MAIN_SEED + N (main series),
    // so the levels and the two series never share random streams.
    private static final long PILOT_SEED = 1000;
    private static final long MAIN_SEED = 2000;
    private static final long TRANSIENT_SEED = 2028;
    private static final int TRANSIENT_RUNS = 5;               // long runs without closing the bank
    private static final double TRANSIENT_HORIZON = 50_000.0;
    private static final double TRANSIENT_STEP = 20.0;          // divides every checkpoint, 480 included
    private static final double[] TRANSIENT_CHECKPOINTS = {480, 1_000, 2_000, 5_000, 10_000, 20_000, 30_000, 40_000, 50_000};
    private static final int DAY_PROFILE_RUNS = 1_000;          // runs averaged for the queue profile during the day
    private static final double DAY_STEP = 10.0;

    // Sections 6.3-6.5: the experiment itself.
    private static final int EXPERIMENT_RUNS = 4_700;           // R found by `java Main runs` (section 6.2.2)
    private static final double DELTA = 0.2;                   // allowed worsening δ of W̄, criterion (6.1)
    private static final double ALPHA = 0.05;                  // significance level of the Fisher test

    // Section 7.2: proposal - four cashiers with a shorter mean service time t̄обс.
    private static final int PROPOSAL_CASHIERS = 4;
    private static final double[] COARSE_SERVICE_TIMES = {3.4, 3.5, 3.6, 3.7, 3.8};
    private static final double COARSE_STEP = 0.1;
    private static final double FINE_STEP = 0.02;
    // Every value of t̄обс has its own seed generator PROPOSAL_SEED + 100·t̄обс (3340, 3350, ..., 3362, ...),
    // so the grid points do not share random streams with each other or with the experiment of section 6.
    private static final long PROPOSAL_SEED = 3000;

    public static void main(String[] args) throws IOException {
        // `java Main transient`: run length and transient period (section 6.2.1, table 6.2, figures 6.2 and 6.3).
        // What it does:
        //   1) 5 long runs of the base variant (N = 5) without closing the bank, 50 000 min each:
        //      the running mean queue L̄ over [0; t] shows whether and when the queue settles (steady state);
        //   2) 1000 ordinary working days for N = 5, 4, 3: the mean queue L(t) every 10 min of the day.
        // Why: the results of the first minutes depend on the start state (empty queues), so we must know
        // whether this transient period has to be cut off. The study shows that the queues do not settle
        // during a working day for any N, so every run models one whole day (from the empty bank at opening
        // to the last customer after closing), and no data are thrown away.
        // Saves transient_long.csv and transient_day.csv for plots.py.
        if (args.length > 0 && args[0].equals("transient")) {
            runTransientStudy();
            return;
        }
        // `java Main runs`: number of runs R (section 6.2.2, tables 6.3-6.5).
        // What it does:
        //   1) pilot series: 20 runs (days) for every N = 5, 4, 3 -> standard deviation s of the wait W̄;
        //   2) R = s² / (ε² (1 - β)) by formula (3.17), ε = 5 % of the mean, β = 0.95; the largest R of
        //      the levels is rounded up to hundreds (4663 -> 4700);
        //   3) main series: R runs for every N -> checks that the achieved accuracy is ≤ 5 % for W̄, L̄ and ρ̄;
        //      if not, R is recalculated and the series is repeated (at most 5 times).
        // Why: one day is random, so the result is a mean over many days. Too few runs give an inaccurate
        // mean, too many waste time; R is the smallest number that gives the required accuracy.
        if (args.length > 0 && args[0].equals("runs")) {
            runRunCountStudy();
            return;
        }
        // `java Main experiment`: the experiment itself (sections 6.3-6.5, tables 6.7-6.11, figure 6.5).
        // What it does:
        //   1) R = 4700 runs (days) for every N = 5, 4, 3 with the seeds of the main series (2000 + N),
        //      so the numbers are the same as in tables 6.4 and 6.5;
        //   2) means of W̄, L̄, ρ̄, W_max, Q_зал, A and the confidence interval W̄ ± ε; load of every cashier;
        //   3) Fisher analysis of variance: is the effect of N on W̄ significant (N = 5, 4, 3 and N = 5, 4);
        //   4) criterion (6.1): is W̄(N) at most 1.2 · W̄(5) = 7.75 min;
        //   5) time balance (6.2): extra waiting of the customers against the cashier time saved.
        // Why: this answers the question of the bank management, whether the number of cashiers can be
        // reduced. Saves experiment_wait.csv for figure 6.5 (plots.py).
        if (args.length > 0 && args[0].equals("experiment")) {
            runExperiment();
            return;
        }
        // `java Main proposals`: trial runs of proposal 2 (section 7.2.2, tables 7.1 and 7.2, figure 7.2).
        // Proposal 2: four cashiers instead of five, but with a shorter mean service time t̄обс.
        // What it does:
        //   1) base variant N = 5, t̄обс = 4.5 min (4700 days) -> limit of criterion (6.1) = 1.2 · W̄(5) = 7.75 min;
        //   2) coarse grid: N = 4, t̄обс = 3.4, 3.5, 3.6, 3.7, 3.8 min, 4700 days each -> W̄ ± ε;
        //   3) fine grid with the step 0.02 min where the upper bound W̄ + ε crosses the limit (3.62 ... 3.68);
        //   4) threshold t* = the largest t̄обс with W̄ + ε <= 7.75 min (t* = 3.64 min, 19 % shorter service),
        //      and the time balance (6.2) against the base variant.
        // Why: with the present service time four cashiers are not acceptable (section 6); this finds how much
        // faster the service must be so that the bank can work with four cashiers without a worse service.
        // Saves proposals_service.csv for figure 7.2 (plots.py).
        if (args.length > 0 && args[0].equals("proposals")) {
            runProposals();
            return;
        }
        // `java Main trace m t0`: event protocol of one day (section 5.4, appendix Б).
        // m  - how many events to print; if not given, TRACE_EVENTS = 40;
        // t0 - model time (min) from which to print; if not given, 0 (start of the day).
        // Example: `java Main trace 8 125.5` prints 8 events starting from t = 125.5 min.
        if (args.length > 0 && args[0].equals("trace")) {
            runTrace(args.length > 1 ? Integer.parseInt(args[1]) : TRACE_EVENTS,
                    args.length > 2 ? Double.parseDouble(args[2]) : 0.0);
            return;
        }

        // No argument: verification of the model (section 5, table 5.1).
        // The inputs are changed one at a time against the base values; the others stay at the base values.

        // Base values of the inputs: the first element of every array (N = 5, τ̄надх = 1 min, t̄обс = 4.5 min).
        int cashiers = CASHIER_COUNTS[0];
        double arrivalInterval = ARRIVAL_INTERVALS[0];
        double serviceTime = SERVICE_TIMES[0];

        // Title and column headers of the table.
        System.out.printf(Locale.ROOT, "Means of %d runs per series. Bank closes at %.0f minutes.%n%n",
                DAYS, BankModel.WORKDAY_MINUTES);
        System.out.printf("%8s %12s %12s %10s %10s %10s %11s %11s %9s %9s%n",
                "Cashiers", "Arrival min", "Service min", "Arrivals", "Wait min",
                "Max wait", "Queue size", "Max queue", "Busy %", "At close");

        // Series 1: all inputs at the base values.
        runSeries(cashiers, arrivalInterval, serviceTime);
        // Series 2-3: other numbers of cashiers N = 4 and 3.
        for (int i = 1; i < CASHIER_COUNTS.length; i++) {
            runSeries(CASHIER_COUNTS[i], arrivalInterval, serviceTime);
        }
        // Series 4-5: other mean intervals between arrivals τ̄надх = 0.8 and 1.25 min.
        for (int i = 1; i < ARRIVAL_INTERVALS.length; i++) {
            runSeries(cashiers, ARRIVAL_INTERVALS[i], serviceTime);
        }
        // Series 6-7: other mean service times t̄обс = 4.0 and 5.0 min.
        for (int i = 1; i < SERVICE_TIMES.length; i++) {
            runSeries(cashiers, arrivalInterval, SERVICE_TIMES[i]);
        }
    }

    // Section 6.2, run length: (1) running time-average of the total queue L(t) on long runs of the base
    // variant without closing the bank; (2) mean queue L(t) during the working day for every level of N.
    // Results are printed and saved to transient_long.csv and transient_day.csv.
    //
    // part 1: for run = 1 .. 5:
    //             customers for 50 000 min (the bank never closes) -> simulate with a Probe
    //         print the running mean L̄ over [0; t] at the checkpoints and the spread between the runs
    // part 2: for N = 5, 4, 3: for day = 1 .. 1000:
    //             ordinary working day -> simulate with a Probe -> add L(t) / 1000 to the profile
    //         print the mean queue L(t) every hour
    private static void runTransientStudy() throws IOException {
        // Base values of the inputs: τ̄надх = 1 min, t̄обс = 4.5 min.
        double arrivalInterval = ARRIVAL_INTERVALS[0];
        double serviceTime = SERVICE_TIMES[0];
        // One seed generator for the whole study: every run (long or one day) gets its own seed from it.
        Random seedGenerator = new Random(TRANSIENT_SEED);

        // ---- Part 1: long runs of the base variant (N = 5) without closing the bank ----
        // The Probe of every run keeps the running mean of the queue L̄ over [0; t] every 20 min.
        BankModel.Probe[] longRuns = new BankModel.Probe[TRANSIENT_RUNS];
        for (int run = 0; run < TRANSIENT_RUNS; run++) {
            Random random = new Random(seedGenerator.nextLong());
            longRuns[run] = new BankModel.Probe(TRANSIENT_STEP, TRANSIENT_HORIZON);
            // Customers arrive during the whole 50 000 min, so the bank works as if it never closes.
            BankModel.simulate(BankModel.generateCustomers(random, arrivalInterval, serviceTime, TRANSIENT_HORIZON),
                    new BankModel.Totals(CASHIER_COUNTS[0]), 0, 0.0, longRuns[run]);
        }

        // Table 6.2: L̄ over [0; t] of every run at the checkpoints t = 480, 1000, ..., 50 000 min.
        System.out.printf(Locale.ROOT, "Long runs: N = %d, no closing, horizon %.0f min, %d runs.%n",
                CASHIER_COUNTS[0], TRANSIENT_HORIZON, TRANSIENT_RUNS);
        System.out.println("Running time-average of the total queue L over [0; t]:");
        System.out.printf("%8s", "t, min");
        for (int run = 1; run <= TRANSIENT_RUNS; run++) {
            System.out.printf("%9s", "run " + run);
        }
        System.out.printf("%9s %9s %9s%n", "mean", "spread", "spread %");
        for (double t : TRANSIENT_CHECKPOINTS) {
            // Index of the checkpoint t in the Probe arrays: point k holds the time (k + 1) · 20 min.
            int k = (int) Math.round(t / TRANSIENT_STEP) - 1;
            // L̄ over [0; t] of the 5 runs at this checkpoint.
            double[] values = new double[TRANSIENT_RUNS];
            for (int run = 0; run < TRANSIENT_RUNS; run++) {
                values[run] = longRuns[run].runningMean[k];
            }
            Stats stats = Stats.of(values);
            System.out.printf(Locale.ROOT, "%8.0f", t);
            for (double v : values) {
                System.out.printf(Locale.ROOT, "%9.2f", v);
            }
            // Mean of the runs, spread = max - min, and the spread in % of the mean. Steady state is reached
            // when the runs agree, i.e. the spread is not more than ε = 5 % (condition (6.3)).
            System.out.printf(Locale.ROOT, "%9.2f %9.2f %9.1f%n", stats.mean(), stats.max() - stats.min(),
                    100 * (stats.max() - stats.min()) / stats.mean());
        }

        // transient_long.csv: L̄ over [0; t] of every run at every grid point (every 20 min), for figure 6.2.
        StringBuilder longCsv = new StringBuilder("t");
        for (int run = 1; run <= TRANSIENT_RUNS; run++) {
            longCsv.append(",run").append(run);
        }
        longCsv.append('\n');
        for (int k = 0; k < longRuns[0].runningMean.length; k++) {
            longCsv.append(String.format(Locale.ROOT, "%.0f", (k + 1) * TRANSIENT_STEP));
            for (BankModel.Probe probe : longRuns) {
                longCsv.append(String.format(Locale.ROOT, ",%.4f", probe.runningMean[k]));
            }
            longCsv.append('\n');
        }
        Files.writeString(Path.of("transient_long.csv"), longCsv, StandardCharsets.UTF_8);

        // ---- Part 2: the queue during an ordinary working day for N = 5, 4, 3 ----
        // Mean total queue at time t of the working day, averaged over DAY_PROFILE_RUNS days.
        // points = 480 / 10 = 48 moments of the day: t = 10, 20, ..., 480 min.
        int points = (int) Math.round(BankModel.WORKDAY_MINUTES / DAY_STEP);
        // profile[level][k]: mean queue at time (k + 1) · 10 min for the level N = FACTOR_LEVELS[level].
        double[][] profile = new double[FACTOR_LEVELS.length][points];
        for (int level = 0; level < FACTOR_LEVELS.length; level++) {
            for (int run = 0; run < DAY_PROFILE_RUNS; run++) {
                Random random = new Random(seedGenerator.nextLong());
                // The Probe records the queue L(t) at every grid point of the day.
                BankModel.Probe probe = new BankModel.Probe(DAY_STEP, BankModel.WORKDAY_MINUTES);
                // One ordinary working day: customers arrive only before closing at 480 min.
                BankModel.simulate(BankModel.generateCustomers(random, arrivalInterval, serviceTime),
                        new BankModel.Totals(FACTOR_LEVELS[level]), 0, 0.0, probe);
                // Add the queue of this day, divided by 1000, so the sum over the days is the mean.
                for (int k = 0; k < points; k++) {
                    profile[level][k] += probe.queueAt[k] / DAY_PROFILE_RUNS;
                }
            }
        }

        // Print the mean queue L(t) every hour (t = 60, 120, ..., 480 min);
        // transient_day.csv gets all points (every 10 min) for figure 6.3.
        System.out.printf(Locale.ROOT, "%nMean total queue L(t) during the day, %d runs per level:%n", DAY_PROFILE_RUNS);
        System.out.printf("%8s", "t, min");
        for (int cashiers : FACTOR_LEVELS) {
            System.out.printf("%9s", "N = " + cashiers);
        }
        System.out.println();
        StringBuilder dayCsv = new StringBuilder("t");
        for (int cashiers : FACTOR_LEVELS) {
            dayCsv.append(",N").append(cashiers);
        }
        dayCsv.append('\n');
        for (int k = 0; k < points; k++) {
            double t = (k + 1) * DAY_STEP;
            dayCsv.append(String.format(Locale.ROOT, "%.0f", t));
            for (int level = 0; level < FACTOR_LEVELS.length; level++) {
                dayCsv.append(String.format(Locale.ROOT, ",%.4f", profile[level][k]));
            }
            dayCsv.append('\n');
            // On the screen only full hours, so the table stays short.
            if (t % 60 == 0) {
                System.out.printf(Locale.ROOT, "%8.0f", t);
                for (int level = 0; level < FACTOR_LEVELS.length; level++) {
                    System.out.printf(Locale.ROOT, "%9.2f", profile[level][k]);
                }
                System.out.println();
            }
        }
        Files.writeString(Path.of("transient_day.csv"), dayCsv, StandardCharsets.UTF_8);
        System.out.println("\nSaved transient_long.csv and transient_day.csv.");
    }

    // Section 6.2, number of runs: pilot series -> standard deviation -> R by formula (3.17),
    // then the main series of R runs per level and the accuracy it achieves.
    //
    // pilot:  for N = 5, 4, 3: 20 days -> mean and s of W̄ -> R(N) by (3.17)
    //         R = largest R(N), rounded up to hundreds
    // main:   repeat (at most 5 times):
    //             R days for every N -> achieved ε for W̄, L̄, ρ̄
    //             if every ε <= 5 % of the mean: done
    //             else: R = new R by (3.17) from the main series, rounded up to hundreds
    private static void runRunCountStudy() {
        System.out.printf(Locale.ROOT, "Required accuracy: eps = %.0f %% of the mean, beta = %.2f, R = s^2 / (eps^2 (1 - beta)).%n%n",
                100 * EPS_SHARE, BETA);
        System.out.printf("Pilot series, %d runs per level:%n", PILOT_RUNS);
        System.out.printf("%8s %10s %10s %10s %10s%n", "N", "Wait min", "s, min", "eps, min", "R (3.17)");
        // ---- Pilot series: 20 days for every level, seeds from 1000 + N ----
        int required = 0;  // the largest R over the levels
        for (int cashiers : FACTOR_LEVELS) {
            // Mean and standard deviation s of the daily mean wait W̄ over 20 days.
            Stats stats = Stats.of(dayResults(cashiers, PILOT_RUNS, new Random(PILOT_SEED + cashiers)).waits());
            // Required accuracy: ε = 5 % of the mean.
            double eps = EPS_SHARE * stats.mean();
            // Formula (3.17): R = s² / (ε² (1 - β)), rounded up to a whole number of runs.
            int runs = (int) Math.ceil(stats.sd() * stats.sd() / (eps * eps * (1 - BETA)));
            // All levels use the same R, so take the largest one.
            required = Math.max(required, runs);
            System.out.printf(Locale.ROOT, "%8d %10.2f %10.2f %10.3f %10d%n", cashiers, stats.mean(), stats.sd(), eps, runs);
        }
        // Round up to hundreds: 4663 -> 4700.
        int runs = roundUpToHundreds(required);
        System.out.printf("Largest R = %d, rounded up to R = %d runs per level.%n", required, runs);

        // The pilot estimate of s is itself random: check the accuracy on the main series and,
        // if it is not reached, repeat with R recalculated from the main series. The seeds of a level
        // do not change, so a longer series contains the runs of the shorter one.
        // The requirement of section 3.5 covers the response W̄ and the auxiliary characteristics L̄ and ρ̄.
        // ---- Main series: R days for every level, seeds from 2000 + N ----
        for (int attempt = 1; attempt <= 5; attempt++) {
            // Simulate R days for every level N = 5, 4, 3.
            BankModel.DayResults[] results = new BankModel.DayResults[FACTOR_LEVELS.length];
            for (int level = 0; level < FACTOR_LEVELS.length; level++) {
                int cashiers = FACTOR_LEVELS[level];
                results[level] = dayResults(cashiers, runs, new Random(MAIN_SEED + cashiers));
            }
            boolean reached = true;  // accuracy is reached for every characteristic and every level
            int needed = 0;          // the largest R by (3.17) from the main series
            // Check three characteristics in turn: W̄ (the response), L̄ and ρ̄.
            String[] names = {"Wait min", "Queue L", "Load rho"};
            for (int metric = 0; metric < names.length; metric++) {
                System.out.printf("%nMain series, %d runs per level, %s:%n", runs, names[metric]);
                System.out.printf("%8s %10s %10s %12s %10s %10s %10s%n",
                        "N", "mean", "s", "achieved eps", "eps %", "<= 5 %", "R (3.17)");
                for (int level = 0; level < FACTOR_LEVELS.length; level++) {
                    Stats stats = Stats.of(results[level].metric(metric));
                    // Achieved accuracy with R runs (6.5): ε = s / √(R (1 - β)); and the same in % of the mean.
                    double achieved = stats.sd() / Math.sqrt(runs * (1 - BETA));
                    double share = 100 * achieved / stats.mean();
                    // R this level would need by (3.17), with s from the main series (more exact than the pilot).
                    double eps = EPS_SHARE * stats.mean();
                    int levelRuns = (int) Math.ceil(stats.sd() * stats.sd() / (eps * eps * (1 - BETA)));
                    reached &= share <= 100 * EPS_SHARE;
                    needed = Math.max(needed, levelRuns);
                    System.out.printf(Locale.ROOT, "%8d %10.4f %10.4f %12.4f %10.2f %10s %10d%n", FACTOR_LEVELS[level],
                            stats.mean(), stats.sd(), achieved, share, share <= 100 * EPS_SHARE ? "yes" : "no", levelRuns);
                }
            }
            // Every ε is within 5 %: R is enough, the study is over.
            if (reached) {
                System.out.printf("Required accuracy is reached with R = %d runs per level.%n", runs);
                return;
            }
            // Not enough: take the new R from the main series and repeat.
            runs = roundUpToHundreds(needed);
            System.out.printf("Required accuracy is not reached: R by the main series = %d, repeat with R = %d.%n",
                    needed, runs);
        }
        // Safety stop, so the program cannot run forever.
        System.out.println("Required accuracy is not reached after 5 attempts: increase the number of runs by hand.");
    }

    private static int roundUpToHundreds(int value) {
        return (int) Math.ceil(value / 100.0) * 100;
    }

    // Sections 6.3-6.5: R runs (working days) for every level of N with the seeds of the main series
    // (MAIN_SEED + N, as in `java Main runs`), so the means coincide with tables 6.4 and 6.5.
    // Prints the characteristics of every level, the Fisher one-way analysis of variance for N = 5, 4, 3
    // and for N = 5, 4, criterion (6.1) and the time balance (6.2); saves experiment_wait.csv for the
    // figure of W̄(N) with confidence intervals.
    //
    // for N = 5, 4, 3: R = 4700 days -> arrays of W̄, L̄, ρ̄, W_max, Q_зал, A
    // print the means and W̄ ± ε (table 6.7), the load of every cashier (table 6.8)
    // ANOVA for N = 5, 4, 3 and for N = 5, 4 (tables 6.9, 6.10)
    // criterion (6.1) and time balance (6.2) (table 6.11)
    private static void runExperiment() throws IOException {
        // ---- Simulation: R = 4700 working days for every level of the factor N ----
        int runs = EXPERIMENT_RUNS;
        BankModel.DayResults[] results = new BankModel.DayResults[FACTOR_LEVELS.length];
        for (int level = 0; level < FACTOR_LEVELS.length; level++) {
            int cashiers = FACTOR_LEVELS[level];
            // Seeds 2000 + N, as in the main series of `java Main runs`.
            results[level] = dayResults(cashiers, runs, new Random(MAIN_SEED + cashiers));
        }
        System.out.printf(Locale.ROOT, "Experiment: factor N = 5, 4, 3; R = %d runs per level; seeds of level N from %d + N.%n",
                runs, MAIN_SEED);

        // Section 6.4: results of the experiments. eps is the achieved accuracy (6.5), the interval is mean ± eps.
        System.out.printf("%nResults (means over the runs):%n");
        System.out.printf("%4s %8s %9s %8s %8s %18s %9s %8s %10s %10s%n", "N", "A", "Wait min", "s", "eps",
                "interval", "Queue L", "Load", "Max wait", "At close");
        StringBuilder csv = new StringBuilder("N,mean,eps,lower,upper\n");
        // Kept for criterion (6.1) and the time balance (6.2) below.
        double[] meanWait = new double[FACTOR_LEVELS.length];
        double[] meanArrivals = new double[FACTOR_LEVELS.length];
        for (int level = 0; level < FACTOR_LEVELS.length; level++) {
            BankModel.DayResults r = results[level];
            Stats wait = Stats.of(r.waits());
            // Achieved accuracy (6.5): ε = s / √(R (1 - β)); the true mean wait lies in W̄ ± ε
            // with probability at least β = 0.95.
            double eps = wait.sd() / Math.sqrt(runs * (1 - BETA));
            meanWait[level] = wait.mean();
            meanArrivals[level] = Stats.of(r.arrivals()).mean();
            // Row of table 6.7: N, A, W̄, s, ε, interval W̄ ± ε, L̄, ρ̄, W_max, Q_зал (all means over the days).
            System.out.printf(Locale.ROOT, "%4d %8.2f %9.2f %8.2f %8.3f %8.2f - %7.2f %9.2f %8.3f %10.2f %10.2f%n",
                    FACTOR_LEVELS[level], meanArrivals[level], wait.mean(), wait.sd(), eps, wait.mean() - eps,
                    wait.mean() + eps, Stats.of(r.queues()).mean(), Stats.of(r.loads()).mean(),
                    Stats.of(r.maxWaits()).mean(), Stats.of(r.remaining()).mean());
            // The same W̄ and interval go to experiment_wait.csv for figure 6.5.
            csv.append(String.format(Locale.ROOT, "%d,%.4f,%.4f,%.4f,%.4f%n", FACTOR_LEVELS[level], wait.mean(), eps,
                    wait.mean() - eps, wait.mean() + eps));
        }
        // Table 6.8: load of every cashier K1 .. KN. K1 is the busiest, because ties go to the leftmost cashier.
        System.out.println("Load of every cashier:");
        for (int level = 0; level < FACTOR_LEVELS.length; level++) {
            System.out.printf("%4d ", FACTOR_LEVELS[level]);
            double[] cashierLoads = results[level].cashierLoads();
            for (int i = 0; i < cashierLoads.length; i++) {
                System.out.printf(Locale.ROOT, "  K%d %.3f", i + 1, cashierLoads[i]);
            }
            System.out.println();
        }
        Files.writeString(Path.of("experiment_wait.csv"), csv, StandardCharsets.UTF_8);

        // Section 6.5: Fisher one-way analysis of variance of the response W̄.
        // Input: the daily W̄ of every level (4700 values per level). F > F_crit means that the difference
        // between the levels comes from N, not from chance.
        double[][] waits = new double[FACTOR_LEVELS.length][];
        for (int level = 0; level < FACTOR_LEVELS.length; level++) {
            waits[level] = results[level].waits();
        }
        Anova.print("N = 5, 4, 3", waits, ALPHA);                            // table 6.9: all three levels
        Anova.print("N = 5, 4", new double[][]{waits[0], waits[1]}, ALPHA);  // table 6.10: 5 against 4 only

        // Criterion (6.1): W̄(N) <= (1 + δ) W̄(5).
        // Fewer cashiers are acceptable only if the mean wait grows by at most δ = 20 %: limit = 1.2 · 6.46 = 7.75 min.
        double limit = (1 + DELTA) * meanWait[0];
        System.out.printf(Locale.ROOT, "%nCriterion (6.1): W(N) <= (1 + %.2f) * W(5) = %.2f min%n", DELTA, limit);
        // level = 1, 2: N = 4 and 3 are compared with the base N = 5 (level 0).
        for (int level = 1; level < FACTOR_LEVELS.length; level++) {
            System.out.printf(Locale.ROOT, "%4d  W = %.2f min, W(N) / W(5) = %.2f, acceptable: %s%n", FACTOR_LEVELS[level],
                    meanWait[level], meanWait[level] / meanWait[0], meanWait[level] <= limit ? "yes" : "no");
        }

        // Time balance (6.2): extra waiting of the customers against the working time of the cashiers saved.
        System.out.printf("%nTime balance (6.2), per working day:%n");
        for (int level = 1; level < FACTOR_LEVELS.length; level++) {
            int cashiers = FACTOR_LEVELS[level];
            // Extra waiting of all customers per day, h: customers A · (W̄(N) - W̄(5)) / 60.
            double extraWait = meanArrivals[level] * (meanWait[level] - meanWait[0]) / 60;
            // Cashier time saved per day, h: (5 - N) cashiers · 480 min / 60.
            double savedWork = (FACTOR_LEVELS[0] - cashiers) * BankModel.WORKDAY_MINUTES / 60;
            // ratio > 1: customers lose more time than the bank saves.
            System.out.printf(Locale.ROOT, "%4d  extra waiting %.1f h, cashier time saved %.1f h, ratio %.1f%n",
                    cashiers, extraWait, savedWork, extraWait / savedWork);
        }
        System.out.println("\nSaved experiment_wait.csv.");
    }

    // Section 7.2, trial runs of the proposal: N = 4 cashiers with the mean service time t̄обс on a coarse grid
    // (COARSE_SERVICE_TIMES), then on a fine grid with the step FINE_STEP inside the coarse interval where the
    // upper confidence bound of W̄ crosses the limit of criterion (6.1). The threshold t* is the largest t̄обс
    // of the grids whose upper bound W̄ + eps does not exceed the limit. The base variant (N = 5, t̄обс = 4.5)
    // uses the main series of section 6, so W̄(5) and the limit coincide with table 6.11.
    // Saves proposals_service.csv for the figure of W̄(t̄обс) with confidence intervals.
    //
    // base:   N = 5, t̄обс = 4.5 min, 4700 days -> W̄(5) -> limit = 1.2 · W̄(5)
    // coarse: for t̄обс = 3.4, 3.5, ..., 3.8: N = 4, 4700 days -> W̄ ± ε (servicePoint)
    // find the interval [low; low + 0.1] where W̄ + ε goes from <= limit to > limit
    // fine:   for t̄обс = low + 0.02, ..., low + 0.08: the same
    // t* = the largest t̄обс of both grids with W̄ + ε <= limit -> print t* and the time balance (6.2)
    private static void runProposals() throws IOException {
        // ---- Base variant: five cashiers, present service time (the same days as in section 6) ----
        int baseCashiers = FACTOR_LEVELS[0];
        BankModel.DayResults base = dayResults(baseCashiers, EXPERIMENT_RUNS, new Random(MAIN_SEED + baseCashiers));
        Stats baseWait = Stats.of(base.waits());
        double baseArrivals = Stats.of(base.arrivals()).mean();
        double baseAtClose = Stats.of(base.remaining()).mean();
        // Limit of criterion (6.1): the mean wait may grow by at most δ = 20 % (7.75 min).
        double limit = (1 + DELTA) * baseWait.mean();
        // Overtime = customers in the bank at closing · service time / cashiers: how long the cashiers
        // still work after 480 min, approximately.
        System.out.printf(Locale.ROOT, "Base variant: N = %d, service %.2f min, R = %d: W = %.2f min, Max wait = %.2f min, "
                        + "at close %.2f (overtime %.1f min).%n", baseCashiers, SERVICE_TIMES[0], EXPERIMENT_RUNS,
                baseWait.mean(), Stats.of(base.maxWaits()).mean(), baseAtClose,
                baseAtClose * SERVICE_TIMES[0] / baseCashiers);
        System.out.printf(Locale.ROOT, "Criterion (6.1): W <= (1 + %.2f) * %.2f = %.2f min; t* = largest service time "
                + "with W + eps <= limit.%n", DELTA, baseWait.mean(), limit);
        System.out.printf(Locale.ROOT, "%nProposal: N = %d, seeds of a service time t from %d + 100 t.%n",
                PROPOSAL_CASHIERS, PROPOSAL_SEED);
        printProposalHeader();

        StringBuilder csv = new StringBuilder("service,grid,runs,mean,eps,lower,upper\n");
        List<ServicePoint> points = new ArrayList<>();  // every grid point simulated, coarse and fine
        // ---- Coarse grid: t̄обс = 3.4 ... 3.8 min with the step 0.1 min ----
        for (double service : COARSE_SERVICE_TIMES) {
            points.add(servicePoint(service, limit, "coarse", csv));
        }
        // The coarse interval [low; low + COARSE_STEP] where the upper bound crosses the limit.
        double low = Double.NaN;
        for (int i = 0; i + 1 < points.size(); i++) {
            // Point i still satisfies the criterion, the next one does not: the threshold is between them.
            if (points.get(i).upper() <= limit && points.get(i + 1).upper() > limit) {
                low = points.get(i).service();
            }
        }
        // No such interval: the coarse grid is too narrow, the fine grid is skipped.
        if (Double.isNaN(low)) {
            System.out.println("The limit is not crossed inside the coarse grid: widen COARSE_SERVICE_TIMES.");
        } else {
            // ---- Fine grid inside [low; low + 0.1] with the step 0.02 min (3.62, 3.64, 3.66, 3.68) ----
            System.out.printf(Locale.ROOT, "%nFine grid inside [%.2f; %.2f] with the step %.2f min:%n",
                    low, low + COARSE_STEP, FINE_STEP);
            printProposalHeader();
            // 0.1 / 0.02 = 5 steps; k = 1 .. 4 gives the inner points (the ends are already simulated).
            int steps = (int) Math.round(COARSE_STEP / FINE_STEP);
            for (int k = 1; k < steps; k++) {
                // Rounded to 0.01 min, so that 3.6 + 0.02 is exactly 3.62 (no 3.6199999...).
                double service = Math.round((low + k * FINE_STEP) * 100) / 100.0;
                points.add(servicePoint(service, limit, "fine", csv));
            }
        }

        // ---- Threshold t*: the largest t̄обс of both grids whose upper bound W̄ + ε is within the limit ----
        // The upper bound is used, not W̄ itself, so the criterion holds even with the random error of the mean.
        ServicePoint best = null;
        for (ServicePoint point : points) {
            if (point.upper() <= limit && (best == null || point.service() > best.service())) {
                best = point;
            }
        }
        // No point satisfies the criterion, or the crossing was not found: report it instead of t*.
        if (best == null) {
            System.out.println("\nNo service time of the grids satisfies criterion (6.1).");
        } else if (Double.isNaN(low)) {
            System.out.printf(Locale.ROOT, "%nThe threshold is not found: t* >= %.2f min.%n", best.service());
        } else {
            // Characteristics at t*: W̄, interval W̄ ± ε, and ρ = t̄обс / (N · τ̄надх) by (3.6).
            Stats wait = Stats.of(best.results().waits());
            double arrivals = Stats.of(best.results().arrivals()).mean();
            double atClose = Stats.of(best.results().remaining()).mean();
            System.out.printf(Locale.ROOT, "%nThreshold t* = %.2f min (%.1f %% shorter than %.2f min), "
                            + "rho = %.3f: W = %.2f min, interval %.2f - %.2f min.%n", best.service(),
                    100 * (1 - best.service() / SERVICE_TIMES[0]), SERVICE_TIMES[0],
                    best.service() / (PROPOSAL_CASHIERS * ARRIVAL_INTERVALS[0]), wait.mean(),
                    wait.mean() - best.eps(), best.upper());
            // Time balance (6.2) against the base variant: cashier time saved and the change of total waiting.
            double savedWork = (baseCashiers - PROPOSAL_CASHIERS) * BankModel.WORKDAY_MINUTES / 60;
            // Change of the total waiting of all customers per day, h: A · W̄ at t* minus A · W̄ of the base.
            double extraWait = (arrivals * wait.mean() - baseArrivals * baseWait.mean()) / 60;
            // Overtime after closing at t*, min (as for the base variant above).
            double overtime = atClose * best.service() / PROPOSAL_CASHIERS;
            System.out.printf(Locale.ROOT, "Per working day: cashier time saved %.1f h, total waiting changes by %.1f h, "
                            + "overtime %.1f min (base %.1f min).%n", savedWork, extraWait, overtime,
                    baseAtClose * SERVICE_TIMES[0] / baseCashiers);
        }
        // All grid points (coarse and fine) with W̄ ± ε, for figure 7.2.
        Files.writeString(Path.of("proposals_service.csv"), csv, StandardCharsets.UTF_8);
        System.out.println("\nSaved proposals_service.csv.");
    }

    // Column headers of table 7.1 (the same for the coarse and the fine grid).
    private static void printProposalHeader() {
        System.out.printf("%7s %6s %6s %8s %9s %7s %7s %17s %8s %7s %9s %9s %9s %6s%n", "t, min", "rho", "R", "A",
                "Wait min", "s", "eps", "interval", "Queue L", "Load", "Max wait", "At close", "Overtime", "(6.1)");
    }

    // R runs of the proposal for one mean service time. As in `java Main runs`, the accuracy of section 3.5
    // (eps <= 5 % of the mean for W̄, L̄ and ρ̄) is checked and, if it is not reached, the series is extended
    // with R recalculated by (3.17); the seeds do not change, so a longer series contains the shorter one.
    //
    // R = 4700; repeat (at most 5 times):
    //     R days with N = 4 and this t̄обс -> R needed by (3.17) for W̄, L̄, ρ̄
    //     if R is enough: stop; else R = needed R, rounded up to hundreds
    // print one row of table 7.1, add it to the csv; "yes" if W̄ + ε <= limit
    private static ServicePoint servicePoint(double service, double limit, String grid, StringBuilder csv) {
        int runs = EXPERIMENT_RUNS;
        BankModel.DayResults results = null;
        for (int attempt = 1; attempt <= 5; attempt++) {
            // Seed of this grid point: 3000 + 100 · t̄обс (3340, 3350, ..., 3362, ...).
            results = dayResults(PROPOSAL_CASHIERS, runs, new Random(PROPOSAL_SEED + Math.round(100 * service)), service);
            // The largest R by (3.17) over W̄, L̄ and ρ̄ (ε = 5 % of the mean).
            int needed = 0;
            for (int metric = 0; metric < 3; metric++) {
                Stats stats = Stats.of(results.metric(metric));
                double eps = EPS_SHARE * stats.mean();
                needed = Math.max(needed, (int) Math.ceil(stats.sd() * stats.sd() / (eps * eps * (1 - BETA))));
            }
            // R is enough for every characteristic: keep these results.
            if (needed <= runs) {
                break;
            }
            // Safety stop: keep the last results and warn.
            if (attempt == 5) {
                System.out.printf(Locale.ROOT, "Accuracy is not reached for t = %.2f after 5 attempts: increase R by hand.%n",
                        service);
                break;
            }
            // Longer series with the same seed: it contains the shorter one.
            runs = roundUpToHundreds(needed);
        }
        // Achieved accuracy (6.5) and the upper bound W̄ + ε, which is compared with the limit.
        Stats wait = Stats.of(results.waits());
        double eps = wait.sd() / Math.sqrt(runs * (1 - BETA));
        double atClose = Stats.of(results.remaining()).mean();
        boolean accepted = wait.mean() + eps <= limit;
        // Row of table 7.1: t̄обс, ρ, R, A, W̄, s, ε, W̄ ± ε, L̄, ρ̄, W_max, Q_зал, overtime, criterion (6.1).
        System.out.printf(Locale.ROOT, "%7.2f %6.3f %6d %8.2f %9.2f %7.2f %7.3f %8.2f - %6.2f %8.2f %7.3f %9.2f %9.2f %9.1f %6s%n",
                service, service / (PROPOSAL_CASHIERS * ARRIVAL_INTERVALS[0]), runs,
                Stats.of(results.arrivals()).mean(), wait.mean(), wait.sd(), eps, wait.mean() - eps, wait.mean() + eps,
                Stats.of(results.queues()).mean(), Stats.of(results.loads()).mean(), Stats.of(results.maxWaits()).mean(),
                atClose, atClose * service / PROPOSAL_CASHIERS, accepted ? "yes" : "no");
        csv.append(String.format(Locale.ROOT, "%.2f,%s,%d,%.4f,%.4f,%.4f,%.4f%n", service, grid, runs, wait.mean(), eps,
                wait.mean() - eps, wait.mean() + eps));
        return new ServicePoint(service, runs, results, eps, wait.mean() + eps);
    }

    // Result of one grid point: t̄обс, number of runs, the results of every day, ε and the upper bound W̄ + ε.
    private record ServicePoint(double service, int runs, BankModel.DayResults results, double eps, double upper) {
    }


    // R working days of the base variant (τ̄надх = 1 min, t̄обс = 4.5 min) with N = `cashiers` cashiers;
    // the model itself is BankModel.dayResults.
    private static BankModel.DayResults dayResults(int cashiers, int runs, Random seeds) {
        return dayResults(cashiers, runs, seeds, SERVICE_TIMES[0]);
    }

    // The same with the mean service time t̄обс as a parameter (section 7.2).
    private static BankModel.DayResults dayResults(int cashiers, int runs, Random seeds, double serviceTime) {
        return BankModel.dayResults(cashiers, runs, seeds, ARRIVAL_INTERVALS[0], serviceTime);
    }

    // Event protocol of the first day of the base series (for the appendix of the report):
    // prints `events` events starting from the model time `from`.
    private static void runTrace(int events, double from) {
        int cashiers = CASHIER_COUNTS[0];
        double arrivalInterval = ARRIVAL_INTERVALS[0];
        double serviceTime = SERVICE_TIMES[0];
        System.out.printf(Locale.ROOT,
                "Event protocol: %d cashiers, arrival exp(%.2f), service exp(%.2f), seed %d, %d events from t = %.1f.%n",
                cashiers, arrivalInterval, serviceTime, FIRST_SEED, events, from);
        System.out.println("n = customers at each cashier (queue + in service) at the moment of arrival.");
        System.out.println();
        BankModel.Totals totals = new BankModel.Totals(cashiers);
        BankModel.simulate(BankModel.generateCustomers(new Random(FIRST_SEED), arrivalInterval, serviceTime),
                totals, events, from);

        // Results of this whole day: the same run is the first one of the base series.
        double queueArea = 0;
        double busyTime = 0;
        int maxQueue = 0;
        for (int i = 0; i < cashiers; i++) {
            queueArea += totals.queueArea[i];
            busyTime += totals.busyTime[i];
            maxQueue = Math.max(maxQueue, totals.maxQueue[i]);
        }
        System.out.printf(Locale.ROOT,
                "%nDay result: arrivals %d, wait %.2f, max wait %.2f, queue %.2f, max queue %d, busy %.2f%%, at close %d%n",
                totals.customers, totals.waitingTime / totals.customers, totals.maxWait,
                queueArea / BankModel.WORKDAY_MINUTES, maxQueue,
                100 * busyTime / (cashiers * BankModel.WORKDAY_MINUTES), totals.remaining);
    }

    // One verification series (section 5): DAYS = 20 working days with the given N, τ̄надх and t̄обс.
    // Prints one row of table 5.1 (means over the days) and the characteristics of every cashier (table 5.2).
    //
    // for day = 0 .. 19:
    //     seed 41 + day (41, ..., 60) -> generate customers -> simulate the day
    //     add the totals of the day to the sums of the series
    // print sum / 20 for every characteristic
    private static void runSeries(int cashiers, double arrivalInterval, double serviceTime) {
        // Sums over all days of the series.
        int customers = 0;          // customers who came (A)
        int remaining = 0;          // customers in the bank at closing (Q_зал)
        double meanWaitSum = 0;     // mean waits W̄ of the days
        double maxWaitSum = 0;      // longest waits W_max of the days
        double maxQueueSum = 0;     // longest queue of the day (the largest over all cashiers)
        double[] queueAreaByCashier = new double[cashiers];  // queue area of every cashier
        double[] busyTimeByCashier = new double[cashiers];   // busy time of every cashier
        double[] maxQueueByCashier = new double[cashiers];   // longest queue of every cashier

        for (int day = 0; day < DAYS; day++) {
            // Seeds 41, 42, ..., 60 are the same in every series: with the same τ̄надх and t̄обс
            // the series serve the same customers, so only the changed input makes the difference.
            Random random = new Random(FIRST_SEED + day);
            BankModel.Totals totals = new BankModel.Totals(cashiers);
            // One working day: customers of the day, then the event loop.
            BankModel.simulate(BankModel.generateCustomers(random, arrivalInterval, serviceTime), totals, 0);
            // Add the results of the day to the sums.
            customers += totals.customers;
            remaining += totals.remaining;
            meanWaitSum += totals.waitingTime / totals.customers;  // W̄ of this day
            maxWaitSum += totals.maxWait;
            int dayMaxQueue = 0;
            for (int i = 0; i < cashiers; i++) {
                queueAreaByCashier[i] += totals.queueArea[i];
                busyTimeByCashier[i] += totals.busyTime[i];
                maxQueueByCashier[i] += totals.maxQueue[i];
                dayMaxQueue = Math.max(dayMaxQueue, totals.maxQueue[i]);  // L_max: the largest of all cashiers
            }
            maxQueueSum += dayMaxQueue;
        }

        // Queue area and busy time of all cashiers together.
        double queueArea = 0;
        double busyTime = 0;
        for (int i = 0; i < cashiers; i++) {
            queueArea += queueAreaByCashier[i];
            busyTime += busyTimeByCashier[i];
        }

        // Total observed time: 20 days of 480 min.
        // Mean queue L̄ = queue area / observed time; load ρ = busy time / (N · observed time).
        double observedTime = DAYS * BankModel.WORKDAY_MINUTES;
        // Row of table 5.1: N, τ̄надх, t̄обс, then the means over the days: A, W̄, W_max, L̄, L_max, ρ (%), Q_зал.
        System.out.printf(Locale.ROOT, "%8d %12.2f %12.2f %10.2f %10.2f %10.2f %11.2f %11.2f %9.2f %9.2f%n",
                cashiers, arrivalInterval, serviceTime, (double) customers / DAYS, meanWaitSum / DAYS,
                maxWaitSum / DAYS, queueArea / observedTime, maxQueueSum / DAYS,
                100 * busyTime / (cashiers * observedTime), (double) remaining / DAYS);
        // Every cashier K1 .. KN: mean queue, mean longest queue, load in % (table 5.2).
        System.out.print("  Per cashier (avg queue / max queue / busy %):");
        for (int i = 0; i < cashiers; i++) {
            System.out.printf(Locale.ROOT, "  K%d %.2f / %.2f / %.2f%%", i + 1,
                    queueAreaByCashier[i] / observedTime, maxQueueByCashier[i] / DAYS,
                    100 * busyTimeByCashier[i] / observedTime);
        }
        System.out.println();
    }
}
