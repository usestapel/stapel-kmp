package stapel.push

/**
 * Where `stapel-push-ui`'s `PushOffers` keeps the answers to its offers: `<offer>:<account>` → until when
 * that offer stays quiet (epoch ms).
 */
public interface PushOfferStore {
    /** Every recorded answer. */
    public suspend fun load(): Map<String, Long>

    /** Replaces them. */
    public suspend fun save(answers: Map<String, Long>)
}

/** A [PushOfferStore] in memory (tests, desktop). */
public class InMemoryPushOfferStore : PushOfferStore {
    /** The answers. */
    public var answers: Map<String, Long> = emptyMap()
        private set

    override suspend fun load(): Map<String, Long> = answers

    override suspend fun save(answers: Map<String, Long>) {
        this.answers = answers
    }
}
