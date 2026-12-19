package ru.enzolu.invest.digest.analysis

/** One report, including deferred checks. A fixed-source lookup also uses a query slot. */
internal class ResearchBudget(
    private val maxPages: Int = 30,
    private val maxExtractions: Int = 10,
) {
    private var queries = 0
    private var candidates = 0
    private var pages = 0
    private var extractions = 0

    init {
        require(maxPages in 0..30 && maxExtractions in 0..10)
    }

    @Synchronized
    fun query(candidate: Boolean = false): Query? {
        if (queries >= 10 || pages >= maxPages || candidate && candidates >= 2) return null
        queries++
        if (candidate) candidates++
        return Reservation()
    }

    /** Charge before I/O, including failed attempts. Never hold the report lock during I/O. */
    sealed interface Query {
        fun <T : Any> search(load: () -> T?): T?
        fun <T : Any> page(load: () -> T?): T?
        fun <T : Any> extract(load: () -> T?): T?
    }

    private inner class Reservation : Query {
        private var searched = false
        private var fetched = 0
        private var extracted = false

        override fun <T : Any> search(load: () -> T?): T? {
            synchronized(this@ResearchBudget) {
                if (searched) return null
                searched = true
            }
            return load()
        }

        override fun <T : Any> page(load: () -> T?): T? {
            synchronized(this@ResearchBudget) {
                if (fetched >= 3 || pages >= maxPages) return null
                fetched++
                pages++
            }
            return load()
        }

        override fun <T : Any> extract(load: () -> T?): T? {
            synchronized(this@ResearchBudget) {
                if (extracted || extractions >= maxExtractions) return null
                extracted = true
                extractions++
            }
            return load()
        }
    }
}
