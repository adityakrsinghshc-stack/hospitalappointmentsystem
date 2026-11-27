package com.hospital.appointments;

import java.util.List;

final class LogisticRegression {
    record Example(double[] features, boolean noShow) {}
    record Metrics(double precision, double recall, double accuracy) {}

    private final double[] weights;
    private final double intercept;

    private LogisticRegression(double[] weights, double intercept) {
        this.weights = weights;
        this.intercept = intercept;
    }

    static LogisticRegression train(List<Example> examples) {
        int dimensions = examples.get(0).features().length;
        double[] weights = new double[dimensions];
        double intercept = 0;
        double step = 0.18 / examples.size();

        for (int epoch = 0; epoch < 900; epoch++) {
            double biasGradient = 0;
            double[] gradient = new double[dimensions];
            for (Example example : examples) {
                double predicted = sigmoid(dot(weights, example.features()) + intercept);
                double error = predicted - (example.noShow() ? 1 : 0);
                biasGradient += error;
                for (int i = 0; i < weights.length; i++) {
                    gradient[i] += error * example.features()[i];
                }
            }
            intercept -= step * biasGradient;
            for (int i = 0; i < dimensions; i++) {
                weights[i] -= step * gradient[i] + 0.001 * weights[i];
            }
        }
        return new LogisticRegression(weights, intercept);
    }

    double predict(double[] features) {
        return sigmoid(dot(weights, features) + intercept);
    }

    double weight(int index) {
        return weights[index];
    }

    double intercept() {
        return intercept;
    }

    Metrics evaluate(List<Example> examples) {
        int truePositive = 0;
        int falsePositive = 0;
        int falseNegative = 0;
        int correct = 0;
        for (Example example : examples) {
            boolean prediction = predict(example.features()) >= 0.5;
            if (prediction == example.noShow()) {
                correct++;
                if (prediction) {
                    truePositive++;
                }
            } else if (prediction) {
                falsePositive++;
            } else {
                falseNegative++;
            }
        }
        return new Metrics(ratio(truePositive, truePositive + falsePositive),
                ratio(truePositive, truePositive + falseNegative), ratio(correct, examples.size()));
    }

    private static double ratio(int numerator, int denominator) {
        return denominator == 0 ? 0 : (double) numerator / denominator;
    }

    private static double dot(double[] weights, double[] features) {
        double sum = 0;
        for (int i = 0; i < weights.length; i++) {
            sum += weights[i] * features[i];
        }
        return sum;
    }

    private static double sigmoid(double logit) {
        return 1.0 / (1.0 + Math.exp(-logit));
    }
}
