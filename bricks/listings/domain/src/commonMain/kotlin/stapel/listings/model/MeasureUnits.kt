package stapel.listings.model

/** The unit families of the parameter engine: what a stored measure is counted in and how to show it in another unit. */
public object MeasureUnits {
    /**
     * One family of units.
     *
     * @property base the unit values are stored in.
     * @property units the factor from each unit to [base]; a temperature is shifted too, so its factors say nothing.
     */
    public class Family internal constructor(public val base: String, public val units: Map<String, Double>) {
        /** [value], counted in [base], in [unit]; unchanged for a unit this family does not have. */
        public fun fromBase(value: Double, unit: String): Double = when (unit) {
            "f" -> value * 9 / 5 + 32
            "k" -> value + 273.15
            else -> value / (units[unit] ?: 1.0)
        }

        /** [value], counted in [unit], in [base]; null for a unit this family does not have. */
        public fun toBase(value: Double, unit: String): Double? = when {
            unit !in units -> null
            unit == "f" -> (value - 32) * 5 / 9
            unit == "k" -> value - 273.15
            else -> value * units.getValue(unit)
        }
    }

    /** The families, by the name a parameter calls its own by. */
    public val families: Map<String, Family> = mapOf(
        "length" to Family("m", mapOf("mm" to 0.001, "cm" to 0.01, "m" to 1.0, "km" to 1000.0, "in" to 0.0254, "ft" to 0.3048, "yd" to 0.9144, "mi" to 1609.344)),
        "weight" to Family("kg", mapOf("mg" to 0.000001, "g" to 0.001, "kg" to 1.0, "t" to 1000.0, "oz" to 0.0283495, "lb" to 0.453592)),
        "area" to Family(
            "m2",
            mapOf(
                "mm2" to 0.000001, "cm2" to 0.0001, "m2" to 1.0, "km2" to 1_000_000.0, "ha" to 10_000.0,
                "in2" to 0.00064516, "ft2" to 0.092903, "yd2" to 0.836127, "ac" to 4046.86, "mi2" to 2_589_988.0,
            ),
        ),
        "volume" to Family(
            "l",
            mapOf("ml" to 0.001, "l" to 1.0, "m3" to 1000.0, "fl_oz" to 0.0295735, "cup" to 0.236588, "pt" to 0.473176, "qt" to 0.946353, "gal" to 3.78541),
        ),
        "temperature" to Family("c", mapOf("c" to 1.0, "f" to 1.0, "k" to 1.0)),
    )

    /** The unit [code] as people write it, for an app whose strings do not name it. */
    public fun symbol(code: String): String = when (code) {
        "c" -> "°C"
        "f" -> "°F"
        "k" -> "K"
        else -> code.replace('_', ' ').replace('2', '²').replace('3', '³')
    }
}
