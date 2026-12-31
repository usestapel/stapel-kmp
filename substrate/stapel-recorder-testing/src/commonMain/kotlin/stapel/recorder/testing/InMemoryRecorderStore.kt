package stapel.recorder.testing

import stapel.runtime.DeviceOnlyStore

/** A [DeviceOnlyStore] in a map, whose writes can be made to fail. */
public class InMemoryRecorderStore : DeviceOnlyStore {
    /** What is stored. */
    public val values: MutableMap<String, String> = mutableMapOf()

    private var left: Int? = null

    /** What a failing write throws. */
    public class WriteFailed : RuntimeException("write failed")

    /** Lets [writes] more writes succeed and fails every one after them. */
    public fun failAfter(writes: Int) {
        left = writes
    }

    /** Writes succeed again. */
    public fun heal() {
        left = null
    }

    /** The value under [key], or null. */
    override suspend fun read(key: String): String? = values[key]

    /** Stores [value] under [key]; null removes it. Throws [WriteFailed] once [failAfter] is used up. */
    override suspend fun write(key: String, value: String?) {
        left?.let {
            if (it == 0) throw WriteFailed()
            left = it - 1
        }
        if (value == null) values.remove(key) else values[key] = value
    }
}
