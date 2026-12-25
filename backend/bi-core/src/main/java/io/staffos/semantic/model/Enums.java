package io.staffos.semantic.model;

/** Enumerations used by the semantic model. */
public final class Enums {
    private Enums() {}

    /** How a metric may be rolled up. */
    public enum Additivity {
        /** Sum over any dimension (GMV). */
        ADDITIVE,
        /** Not summable over time (stock, balance): roll up with the period's last value. */
        SEMI_ADDITIVE,
        /** Ratios and distinct counts: recompute from numerator and denominator. */
        NON_ADDITIVE
    }

    /** Lifecycle of a caliber version. Active versions are read-only. */
    public enum CaliberStatus {
        DRAFT,
        REVIEW,
        ACTIVE,
        RETIRED
    }

    /** Kind of metric. */
    public enum MetricType {
        ATOMIC,
        DERIVED,
        COMPOSITE
    }

    /** Which direction is good; drives comparisons and alerts. */
    public enum Polarity {
        HIGHER_BETTER,
        LOWER_BETTER,
        NEUTRAL
    }

    /** Kind of dimension. */
    public enum DimensionType {
        NORMAL,
        TIME,
        GEO,
        HIERARCHY
    }

    /** Semantic role of a dataset field. */
    public enum SemanticType {
        MEASURE,
        DIMENSION,
        TIME,
        IDENTIFIER
    }

    /** Cardinality of a join from the dataset's base table to a joined table. */
    public enum Cardinality {
        ONE_TO_ONE,
        MANY_TO_ONE,
        ONE_TO_MANY
    }

    /** How a joined table is attached: inner drops unmatched base rows, left keeps them. */
    public enum JoinType {
        INNER,
        LEFT
    }

    /** Kind of dataset. */
    public enum DatasetType {
        SINGLE_TABLE,
        STAR,
        WIDE,
        SQL_VIEW
    }

    /** Aggregate functions a caliber may use. */
    public enum AggFunction {
        SUM,
        COUNT,
        COUNT_DISTINCT,
        AVG,
        MIN,
        MAX
    }

    /** Status of a verified question-to-query example. */
    public enum VerifiedQueryStatus {
        ACTIVE,
        NEEDS_REVIEW,
        DISABLED
    }
}
