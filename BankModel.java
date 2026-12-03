import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

// Model of the bank branch: N cashiers, a separate queue to every cashier, a customer joins the shortest
// queue (the leftmost one on a tie). One run of the model is one working day of 480 minutes.
final class BankModel {
    static final double WORKDAY_MINUTES = 480.0;
    static final double FREE = Double.POSITIVE_INFINITY;  // finish time of an idle cashier

    private BankModel() {
    }

    // Characteristics of every run (working day): mean wait W̄ (3.12), mean total queue L̄ (3.8) and
    // mean load of the cashiers ρ̄ (3.11). Each run uses its own seed from the generator `seeds`.
    // Also kept per run: maximum wait W_max (3.13), customers in the bank at closing Q_зал (3.14),
    // arrivals A (3.15); and the load of every cashier averaged over the runs.
    // The mean interval between arrivals τ̄надх and the mean service time t̄обс are parameters.
    //
    // for every run (working day):
    //     new day with its own seed -> generate customers -> simulate the day
    //     from the totals of the day: W̄, L̄, ρ̄, W_max, Q_зал, A  -> store in the arrays
    // return the arrays (one value per day): the modes then take the mean, s and ε from them
    static DayResults dayResults(int cashiers, int runs, Random seeds, double arrivalInterval,
                                  double serviceTime) {
        // One value per run (day) for every characteristic.
        double[] waits = new double[runs];      // mean wait W̄ of the day
        double[] queues = new double[runs];     // mean total queue L̄ of the day
        double[] loads = new double[runs];      // mean load ρ̄ of the cashiers
        double[] maxWaits = new double[runs];   // longest wait W_max of the day
        double[] remaining = new double[runs];  // customers in the bank at closing Q_зал
        double[] arrivals = new double[runs];   // customers who came during the day A
        double[] cashierLoads = new double[cashiers];  // load of every cashier, averaged over all runs
        for (int run = 0; run < runs; run++) {
            // Every day gets its own seed from the generator `seeds`, so the days are independent
            // and the same `seeds` start always gives the same days (results can be repeated).
            Random random = new Random(seeds.nextLong());
            Totals totals = new Totals(cashiers);
            // One working day: customers of the day, then the event loop.
            simulate(generateCustomers(random, arrivalInterval, serviceTime), totals, 0);
            // Add up the queue area and the busy time of all cashiers.
            double queueArea = 0;
            double busyTime = 0;
            for (int i = 0; i < cashiers; i++) {
                queueArea += totals.queueArea[i];
                busyTime += totals.busyTime[i];
                // Load of cashier i on this day (busy time / 480), divided by runs to get the mean at once.
                cashierLoads[i] += totals.busyTime[i] / WORKDAY_MINUTES / runs;
            }
            // Characteristics of this day:
            waits[run] = totals.waitingTime / totals.customers;   // W̄ = total wait / number of customers
            queues[run] = queueArea / WORKDAY_MINUTES;             // L̄ = queue area / 480
            loads[run] = busyTime / (cashiers * WORKDAY_MINUTES);  // ρ̄ = busy time / (N · 480)
            maxWaits[run] = totals.maxWait;
            remaining[run] = totals.remaining;
            arrivals[run] = totals.customers;
        }
        return new DayResults(waits, queues, loads, maxWaits, remaining, arrivals, cashierLoads);
    }

    record DayResults(double[] waits, double[] queues, double[] loads, double[] maxWaits,
                      double[] remaining, double[] arrivals, double[] cashierLoads) {
        double[] metric(int index) {
            return switch (index) {
                case 0 -> waits;
                case 1 -> queues;
                default -> loads;
            };
        }
    }

    static List<Customer> generateCustomers(Random random, double arrivalInterval, double serviceTime) {
        return generateCustomers(random, arrivalInterval, serviceTime, WORKDAY_MINUTES);
    }

    // Customers arriving in [0; horizon): the working day, or a long run of the transient study.
    // All customers are generated before the run, so with the same seed the variants with N = 5, 4, 3
    // serve the same customers with the same service times (common random numbers).
    //
    // arrival = exp(1.0)
    // while arrival < 480:
    //     add Customer(id, arrival, serviceTime = exp(4.5))
    //     arrival += exp(1.0)
    static List<Customer> generateCustomers(Random random, double arrivalInterval, double serviceTime,
                                                    double horizon) {
        List<Customer> customers = new ArrayList<>();
        // Moment of the first arrival: the first interval between arrivals, exp(τ̄надх).
        double arrival = exponential(random, arrivalInterval);
        // After the bank closes (horizon) nobody new comes in.
        while (arrival < horizon) {
            // Customer number id = 1, 2, ...; the service time exp(t̄обс) is drawn now, at arrival.
            customers.add(new Customer(customers.size() + 1, arrival, exponential(random, serviceTime)));
            // The next customer comes one more random interval exp(τ̄надх) later.
            arrival += exponential(random, arrivalInterval);
        }
        return customers;
    }

    // Exponential random number with the given mean by the inverse transform: -mean · ln(1 - U),
    // U uniform on [0; 1). log1p(-U) = ln(1 - U), and 1 - U > 0, so the logarithm is always defined.
    private static double exponential(Random random, double mean) {
        return -mean * Math.log1p(-random.nextDouble());
    }

    static void simulate(List<Customer> customers, Totals totals, int traceEvents) {
        simulate(customers, totals, traceEvents, 0.0, null);
    }

    static void simulate(List<Customer> customers, Totals totals, int traceEvents, double traceFrom) {
        simulate(customers, totals, traceEvents, traceFrom, null);
    }

    // One run (working day) of the model with the next-event time advance.
    // traceEvents > 0 prints the event protocol: traceEvents events starting from the model time traceFrom.
    // probe != null records the total queue L(t) on a time grid (transient study).
    //
    // loop:
    //     arrival   = time of the next customer             (∞ if the list is empty, i.e. after closing)
    //     finishing = cashier with the smallest finish       (∞ if all cashiers are idle)
    //     if both are ∞: break                               the day is over
    //
    //     if arrival < finish:                               ARRIVAL
    //         pick the cashier with the minimum n_i          strict "<", so the leftmost wins a tie
    //         if that cashier is idle: startService now
    //         else: put the customer at the end of its queue, update maxQueue
    //     else:                                              FINISH
    //         take the first customer from that cashier's queue (FIFO)
    //         if the queue is empty: the cashier becomes idle (finish = ∞)
    //         else: startService(next customer, at time = finish)
    static void simulate(List<Customer> customers, Totals totals, int traceEvents, double traceFrom,
                                 Probe probe) {
        // Initial state: all cashiers are idle (finish = FREE = ∞), all queues are empty.
        Cashier[] cashiers = new Cashier[totals.busyTime.length];
        for (int i = 0; i < cashiers.length; i++) {
            cashiers[i] = new Cashier();
        }
        // A: all customers of the day are generated in advance, so their number is known at once.
        totals.customers += customers.size();
        int nextCustomer = 0;          // index of the next customer to arrive
        int printed = 0;               // events already printed to the protocol
        boolean closePrinted = false;  // the CLOSE line is printed only once

        // Event loop: every pass handles one event, ARRIVAL or FINISH, whichever comes first.
        while (true) {
            // Moment of the next arrival; ∞ when every customer has already arrived (after closing).
            double arrival = nextCustomer < customers.size() ? customers.get(nextCustomer).arrival() : FREE;
            // Cashier whose service ends first; its finish is ∞ if all cashiers are idle.
            int finishing = 0;
            for (int i = 1; i < cashiers.length; i++) {
                if (cashiers[i].finish < cashiers[finishing].finish) {
                    finishing = i;
                }
            }

            double finish = cashiers[finishing].finish;
            // Model time jumps straight to the nearest event: nothing changes between events.
            double now = Math.min(arrival, finish);
            // Transient study only: the total queue stayed constant from the previous event until `now`.
            if (probe != null) {
                probe.advance(now, customersWaiting(cashiers));
            }
            // Event protocol: events from traceFrom on, at most traceEvents of them;
            // the CLOSE line is printed before the first event after 480 min.
            boolean trace = now < FREE && now >= traceFrom && printed < traceEvents;
            if (trace) {
                printed++;
                if (!closePrinted && now >= WORKDAY_MINUTES) {
                    closePrinted = true;
                    System.out.printf(Locale.ROOT, "t=%8.3f  CLOSE    bank closes, no new arrivals, n=%s%n",
                            WORKDAY_MINUTES, customersAtCashiers(cashiers));
                }
            }
            // ARRIVAL: the next customer comes before any service ends.
            // (If both happen at the same moment, FINISH is handled first and frees the place.)
            if (arrival < finish) {
                Customer customer = customers.get(nextCustomer++);
                // Shortest queue: customers waiting plus the one in service (n_i);
                // strict "<", so ties go to the leftmost cashier.
                int selected = 0;
                for (int i = 1; i < cashiers.length; i++) {
                    if (cashiers[i].customersAtCashier() < cashiers[selected].customersAtCashier()) {
                        selected = i;
                    }
                }
                // n = (n_1, ..., n_N) before the customer joins, for the protocol.
                String state = trace ? customersAtCashiers(cashiers) : "";

                Cashier cashier = cashiers[selected];
                if (cashier.finish == FREE) {
                    // The cashier is idle: service starts at once, the wait is 0.
                    startService(cashier, selected, customer, arrival, totals);
                    if (trace) {
                        System.out.printf(Locale.ROOT, "t=%8.3f  ARRIVAL  c%-4d n=%s -> K%d, service starts, ends at %.3f%n",
                                arrival, customer.id(), state, selected + 1, cashier.finish);
                    }
                } else {
                    // The cashier is busy: the customer joins the end of its queue (FIFO);
                    // update the maximum queue length of this cashier.
                    cashier.queue.addLast(customer);
                    totals.maxQueue[selected] = Math.max(totals.maxQueue[selected], cashier.queue.size());
                    if (trace) {
                        System.out.printf(Locale.ROOT, "t=%8.3f  ARRIVAL  c%-4d n=%s -> K%d, waits, queue K%d = %d%n",
                                arrival, customer.id(), state, selected + 1, selected + 1, cashier.queue.size());
                    }
                }
            }
            // FINISH: a cashier ends service, the served customer leaves the bank.
            else if (finish < FREE) {
                Cashier cashier = cashiers[finishing];
                Customer done = cashier.current;
                // The first customer of this cashier's queue (FIFO); null if nobody is waiting.
                Customer customer = cashier.queue.pollFirst();
                if (customer == null) {
                    // Nobody is waiting: the cashier becomes idle (finish = ∞).
                    cashier.finish = FREE;
                    cashier.current = null;
                    if (trace) {
                        System.out.printf(Locale.ROOT, "t=%8.3f  FINISH   K%d   c%d leaves, K%d is free%n",
                                finish, finishing + 1, done.id(), finishing + 1);
                    }
                } else {
                    // The next customer starts service at the moment the previous one leaves.
                    startService(cashier, finishing, customer, finish, totals);
                    if (trace) {
                        System.out.printf(Locale.ROOT, "t=%8.3f  FINISH   K%d   c%d leaves, c%d starts (waited %.3f), ends at %.3f%n",
                                finish, finishing + 1, done.id(), customer.id(), finish - customer.arrival(), cashier.finish);
                    }
                }
            }
            // No arrivals left and all cashiers are idle: the day, overtime after closing included, is over.
            else {
                break;
            }
        }
    }

    // Total queue length: customers waiting at all cashiers, not counting those in service.
    private static int customersWaiting(Cashier[] cashiers) {
        int waiting = 0;
        for (Cashier cashier : cashiers) {
            waiting += cashier.queue.size();
        }
        return waiting;
    }

    private static String customersAtCashiers(Cashier[] cashiers) {
        StringBuilder state = new StringBuilder("(");
        for (int i = 0; i < cashiers.length; i++) {
            state.append(i == 0 ? "" : ",").append(cashiers[i].customersAtCashier());
        }
        return state.append(")").toString();
    }

    // Cashier `index` starts serving `customer` at the model time `time`.
    // All statistics of the day are collected here, once per customer.
    private static void startService(Cashier cashier, int index, Customer customer, double time, Totals totals) {
        // The cashier is now busy with this customer until time + service time.
        cashier.current = customer;
        cashier.finish = time + customer.serviceTime();
        // Waiting time of the customer: from arrival to the start of service (0 if the cashier was idle).
        double wait = time - customer.arrival();
        // Sum of waits (for the mean wait W̄) and the longest wait of the day (W_max).
        totals.waitingTime += wait;
        totals.maxWait = Math.max(totals.maxWait, wait);
        // Queue area = sum of the waiting times of all customers. Only the part before closing (480 min)
        // counts, because the mean queue L̄ is taken over the working day: L̄ = area / 480.
        totals.queueArea[index] += Math.min(time, WORKDAY_MINUTES) - customer.arrival();
        // Busy time of the cashier: only the part of the service inside the working day
        // (0 if the service starts after closing). Load ρ = busy time / 480.
        totals.busyTime[index] += Math.max(0.0, Math.min(cashier.finish, WORKDAY_MINUTES) - time);
        // Service ends after closing: the customer is still in the bank at 480 min (Q_зал).
        if (cashier.finish > WORKDAY_MINUTES) {
            totals.remaining++;
        }
    }

    record Customer(int id, double arrival, double serviceTime) {
    }

    private static final class Cashier {
        private final ArrayDeque<Customer> queue = new ArrayDeque<>();
        private Customer current;
        private double finish = FREE;

        // n_i = q_i + s_i: customers waiting plus the one being served.
        private int customersAtCashier() {
            return queue.size() + (finish == FREE ? 0 : 1);
        }
    }

    // Total queue L(t) observed at the grid points t_k = k * step, k = 1, ..., horizon / step:
    // queueAt[k - 1] is L(t_k), runningMean[k - 1] is the time-average of L over [0; t_k].
    static final class Probe {
        private final double step;
        final double[] queueAt;
        final double[] runningMean;
        private int next;
        private double area;
        private double last;

        Probe(double step, double horizon) {
            this.step = step;
            int points = (int) Math.round(horizon / step);
            queueAt = new double[points];
            runningMean = new double[points];
        }

        // The queue was equal to `waiting` on [last; now): record the grid points of this interval.
        private void advance(double now, int waiting) {
            double end = Math.min(now, queueAt.length * step);
            while (next < queueAt.length && (next + 1) * step <= end) {
                double t = (next + 1) * step;
                area += waiting * (t - last);
                last = t;
                queueAt[next] = waiting;
                runningMean[next] = area / t;
                next++;
            }
            if (end > last) {
                area += waiting * (end - last);
                last = end;
            }
        }
    }
    static final class Totals {
        final double[] queueArea;
        final double[] busyTime;
        final int[] maxQueue;
        int customers;
        int remaining;
        double waitingTime;
        double maxWait;

        Totals(int cashiers) {
            queueArea = new double[cashiers];
            busyTime = new double[cashiers];
            maxQueue = new int[cashiers];
        }
    }
}
