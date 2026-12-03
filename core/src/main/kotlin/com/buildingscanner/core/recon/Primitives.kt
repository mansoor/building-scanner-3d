package com.buildingscanner.core.recon

/** Growable primitive arrays and a primitive hash map, so meshing millions of vertices does not box every value. */

internal class FloatList(capacity: Int = 1024) {
    var data = FloatArray(capacity); private set
    var size = 0; private set

    fun add(v: Float) {
        if (size == data.size) data = data.copyOf(size * 2)
        data[size++] = v
    }

    fun toArray(): FloatArray = data.copyOf(size)
}

internal class IntList(capacity: Int = 1024) {
    var data = IntArray(capacity); private set
    var size = 0; private set

    fun add(v: Int) {
        if (size == data.size) data = data.copyOf(size * 2)
        data[size++] = v
    }

    fun toArray(): IntArray = data.copyOf(size)
}

internal class ByteList(capacity: Int = 1024) {
    var data = ByteArray(capacity); private set
    var size = 0; private set

    fun add(v: Byte) {
        if (size == data.size) data = data.copyOf(size * 2)
        data[size++] = v
    }

    fun toArray(): ByteArray = data.copyOf(size)
}

/** Open-addressing map from Long keys to non-negative Int values. */
internal class LongIntMap(expected: Int = 1024) {
    private var keys: LongArray
    private var values: IntArray
    private var mask: Int
    var size = 0; private set

    init {
        var cap = 16
        while (cap < expected * 2) cap = cap shl 1
        keys = LongArray(cap)
        values = IntArray(cap) { EMPTY }
        mask = cap - 1
    }

    private fun slot(key: Long): Int {
        var h = key * -0x61c8864680b583ebL
        h = h xor (h ushr 32)
        return h.toInt() and mask
    }

    /** Returns the stored value, or -1 when the key is absent. */
    fun get(key: Long): Int {
        var i = slot(key)
        while (true) {
            val v = values[i]
            if (v == EMPTY) return -1
            if (keys[i] == key) return v
            i = (i + 1) and mask
        }
    }

    fun put(key: Long, value: Int) {
        if (size * 2 >= keys.size) grow()
        var i = slot(key)
        while (true) {
            if (values[i] == EMPTY) {
                keys[i] = key
                values[i] = value
                size++
                return
            }
            if (keys[i] == key) {
                values[i] = value
                return
            }
            i = (i + 1) and mask
        }
    }

    private fun grow() {
        val oldKeys = keys
        val oldValues = values
        val cap = oldKeys.size shl 1
        keys = LongArray(cap)
        values = IntArray(cap) { EMPTY }
        mask = cap - 1
        size = 0
        for (i in oldKeys.indices) if (oldValues[i] != EMPTY) put(oldKeys[i], oldValues[i])
    }

    private companion object {
        const val EMPTY = -1
    }
}
