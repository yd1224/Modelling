// Mean, standard deviation (with n - 1), minimum and maximum of a sample: one value per run.
record Stats(double mean, double sd, double min, double max) {
    static Stats of(double[] values) {
        double sum = 0;
        double min = Double.POSITIVE_INFINITY;
        double max = -Double.POSITIVE_INFINITY;
        for (double v : values) {
            sum += v;
            min = Math.min(min, v);
            max = Math.max(max, v);
        }
        double mean = sum / values.length;
        double squares = 0;
        for (double v : values) {
            squares += (v - mean) * (v - mean);
        }
        return new Stats(mean, Math.sqrt(squares / (values.length - 1)), min, max);
    }
}
