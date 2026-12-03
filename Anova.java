import java.util.Locale;

// Fisher one-way analysis of variance and the critical value of the Fisher distribution (section 6.5).
final class Anova {
    private Anova() {
    }

    // One-way analysis of variance (Fisher) of the groups y[j][s], j - level of the factor, s - run.
    static void print(String title, double[][] groups, double alpha) {
        int q = groups.length;
        int p = groups[0].length;
        double[] means = new double[q];
        double grand = 0;
        for (int j = 0; j < q; j++) {
            means[j] = Stats.of(groups[j]).mean();
            grand += means[j] / q;
        }
        double ssFactor = 0;
        double ssResidual = 0;
        for (int j = 0; j < q; j++) {
            ssFactor += p * (means[j] - grand) * (means[j] - grand);
            for (double y : groups[j]) {
                ssResidual += (y - means[j]) * (y - means[j]);
            }
        }
        int dfFactor = q - 1;
        int dfResidual = q * (p - 1);
        double dFactor = ssFactor / dfFactor;
        double dResidual = ssResidual / dfResidual;
        double f = dFactor / dResidual;
        double critical = fisherQuantile(1 - alpha, dfFactor, dfResidual);

        System.out.printf(Locale.ROOT, "%nAnalysis of variance, %s (q = %d, p = %d):%n", title, q, p);
        System.out.printf("%-10s %16s %8s %16s%n", "Source", "Sum of squares", "df", "Variance");
        System.out.printf(Locale.ROOT, "%-10s %16.2f %8d %16.2f%n", "Factor", ssFactor, dfFactor, dFactor);
        System.out.printf(Locale.ROOT, "%-10s %16.2f %8d %16.2f%n", "Residual", ssResidual, dfResidual, dResidual);
        System.out.printf(Locale.ROOT, "%-10s %16.2f %8d%n", "Total", ssFactor + ssResidual, q * p - 1);
        System.out.printf(Locale.ROOT, "F = %.2f, F critical (alpha = %.2f; %d; %d) = %.3f -> factor %s%n", f, alpha,
                dfFactor, dfResidual, critical, f > critical ? "is significant" : "is not significant");
    }

    // Critical value of the Fisher distribution: x with P(F(d1, d2) <= x) = probability, by bisection on the CDF.
    private static double fisherQuantile(double probability, int d1, int d2) {
        double low = 0;
        double high = 1;
        while (fisherCdf(high, d1, d2) < probability) {
            high *= 2;
        }
        for (int i = 0; i < 200; i++) {
            double middle = (low + high) / 2;
            if (fisherCdf(middle, d1, d2) < probability) {
                low = middle;
            } else {
                high = middle;
            }
        }
        return (low + high) / 2;
    }

    private static double fisherCdf(double x, int d1, int d2) {
        return regularizedBeta(d1 * x / (d1 * x + d2), d1 / 2.0, d2 / 2.0);
    }

    // Regularized incomplete beta function I_x(a, b), continued fraction (Numerical Recipes, betai and betacf).
    private static double regularizedBeta(double x, double a, double b) {
        if (x <= 0) {
            return 0;
        }
        if (x >= 1) {
            return 1;
        }
        double front = Math.exp(logGamma(a + b) - logGamma(a) - logGamma(b) + a * Math.log(x) + b * Math.log(1 - x));
        if (x < (a + 1) / (a + b + 2)) {
            return front * betaFraction(x, a, b) / a;
        }
        return 1 - front * betaFraction(1 - x, b, a) / b;
    }

    private static double betaFraction(double x, double a, double b) {
        double tiny = 1e-300;
        double c = 1;
        double d = 1 - (a + b) * x / (a + 1);
        d = 1 / (Math.abs(d) < tiny ? tiny : d);
        double h = d;
        for (int m = 1; m <= 100_000; m++) {
            int m2 = 2 * m;
            double aa = m * (b - m) * x / ((a - 1 + m2) * (a + m2));
            d = 1 + aa * d;
            d = 1 / (Math.abs(d) < tiny ? tiny : d);
            c = 1 + aa / c;
            c = Math.abs(c) < tiny ? tiny : c;
            h *= d * c;
            aa = -(a + m) * (a + b + m) * x / ((a + m2) * (a + 1 + m2));
            d = 1 + aa * d;
            d = 1 / (Math.abs(d) < tiny ? tiny : d);
            c = 1 + aa / c;
            c = Math.abs(c) < tiny ? tiny : c;
            double step = d * c;
            h *= step;
            if (Math.abs(step - 1) < 1e-15) {
                break;
            }
        }
        return h;
    }

    // ln Γ(x), Lanczos approximation.
    private static double logGamma(double x) {
        double[] coefficients = {76.18009172947146, -86.50532032941677, 24.01409824083091,
                -1.231739572450155, 0.1208650973866179e-2, -0.5395239384953e-5};
        double y = x;
        double tmp = x + 5.5;
        tmp -= (x + 0.5) * Math.log(tmp);
        double series = 1.000000000190015;
        for (double coefficient : coefficients) {
            series += coefficient / ++y;
        }
        return -tmp + Math.log(2.5066282746310005 * series / x);
    }
}
