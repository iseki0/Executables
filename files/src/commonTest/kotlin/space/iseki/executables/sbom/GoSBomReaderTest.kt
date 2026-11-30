package space.iseki.executables.sbom

import space.iseki.executables.common.ByteArrayDataAccessor
import space.iseki.executables.common.DataAccessor
import space.iseki.executables.common.EOFException
import space.iseki.executables.common.IOException
import space.iseki.executables.elf.ElfFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

class GoSBomReaderTest {
    @Test
    fun legacyStringsUseTheirPointerWidthAndByteOrderAcrossMappings() {
        for (pointerSize in listOf(4, 8)) {
            for (bigEndian in listOf(false, true)) {
                val (header, strings) = legacy(pointerSize, bigEndian)
                val info = read(elf(header, strings))
                val label = "pointerSize=$pointerSize, bigEndian=$bigEndian"
                assertEquals("go1.17", info.version, label)
                val build = assertNotNull(info.buildInfo, label)
                assertEquals("go1.17", build.goVersion, label)
                assertEquals("example.com/legacy", build.path, label)
                assertEquals("v1.2.3", build.main?.version, label)
            }
        }
    }

    @Test
    fun inlineStringsIgnorePointerSizeAndByteOrderAndMayEndAtEof() {
        // The final empty module string occupies one byte, with no padding after it.
        val info = read(elf(inlineBlob(pointerSize = 0, flags = 3)))
        assertEquals(VERSION, info.version)
        assertNull(info.buildInfo)
    }

    @Test
    fun inlineModuleFramingAndMultibyteVarintsPreserveBuildInformation() {
        val setting = "x".repeat(100)
        val module = frame("path\texample.com/app\nmod\texample.com/app\tv1.2.3\th1:main\nbuild\tkey=$setting\n")
        val info = read(elf(inlineBlob(module = module)))
        val build = assertNotNull(info.buildInfo)
        assertEquals(VERSION, build.goVersion)
        assertEquals("example.com/app", build.path)
        assertEquals("h1:main", build.main?.sum)
        assertEquals(listOf(GoBuildSetting("key", setting)), build.settings)
    }

    @Test
    fun absentModuleFramingIsIgnoredButInvalidFramedMetadataIsAnError() {
        val unframed = "path\texample.com/app\n".encodeToByteArray()
        assertNull(read(elf(inlineBlob(module = unframed))).buildInfo)

        val failure = assertFailsWith<GoSBomReadingException> {
            read(elf(inlineBlob(module = frame("mod\tmissing-fields\n"))))
        }
        assertNotNull(failure.cause)
    }

    @Test
    fun findsAHeaderAcrossTheScanBoundaryAndInTheShortFinalChunk() {
        val blob = inlineBlob()
        for (offset in listOf(CHUNK_SIZE - 16, CHUNK_SIZE)) {
            val data = ByteArray(offset + blob.size)
            blob.copyInto(data, offset)
            assertEquals(VERSION, read(elf(data)).version, "offset=$offset")
        }
    }

    @Test
    fun missingMisalignedAndTruncatedMagicAreNotGoExecutables() {
        val misaligned = ByteArray(96).also { inlineBlob().copyInto(it, 7) }
        val cases = listOf(ByteArray(64), misaligned, MAGIC.copyOf())
        for (data in cases) {
            ElfFile.open(ByteArrayDataAccessor(elf(data))).use { file ->
                assertFailsWith<SBomNotFoundException> { GoSBom.readFrom(file) }
                assertNull(GoSBom.readFromOrNull(file))
            }
        }
    }

    @Test
    fun namedBuildInfoSectionTakesPrecedenceOverWritableSegmentSelection() {
        val blob = inlineBlob()
        assertFailsWith<SBomNotFoundException> { read(elf(blob, dataFlags = 4)) }
        assertEquals(VERSION, read(elf(blob, dataFlags = 4, sectionSize = blob.size)).version)
    }

    @Test
    fun scanDoesNotReadBeyondTheSelectedBuildInfoSection() {
        val accessor = TestAccessor(elf(ByteArray(128), sectionSize = 32))
        ElfFile.open(accessor).use { file ->
            // Headers and section names are already parsed. The rest of the load
            // segment is unrelated data and must not be read while searching.
            accessor.readEnd = DATA_OFFSET + 32L
            assertFailsWith<SBomNotFoundException> { GoSBom.readFrom(file) }
        }
    }

    @Test
    fun malformedInlineLengthsFailWithoutTruncatingOrZeroFilling() {
        val version = stringBytes(VERSION.encodeToByteArray())
        val payloads = listOf(
            "unterminated varint" to byteArrayOf(0x80.toByte()),
            "overflowing varint" to (ByteArray(9) { 0x80.toByte() } + byteArrayOf(2)),
            // This would wrap to a seven-byte allocation if converted to Int first.
            "length above UInt range" to (uvarint(0x1_0000_0007UL) + "go1.17x".encodeToByteArray()),
            "truncated version" to (uvarint(20UL) + "short".encodeToByteArray()),
            "truncated module" to (version + uvarint(20UL) + "short".encodeToByteArray()),
        )
        for ((label, payload) in payloads) {
            assertFailsWith<GoSBomReadingException>(label) { read(elf(header(flags = 2) + payload)) }
        }
    }

    @Test
    fun legacyPointerSizesAndUnmappedPointersAreRejected() {
        assertFailsWith<GoSBomReadingException> { read(elf(header(pointerSize = 3))) }

        val (header, strings) = legacy(8, false)
        val missingStringHeader = header.copyOf().also { it.put(16, 8, UNMAPPED_ADDRESS) }
        val missingStringData = strings.copyOf().also { it.put(0, 8, UNMAPPED_ADDRESS) }
        assertFailsWith<SBomNotFoundException> { read(elf(missingStringHeader, strings)) }
        assertFailsWith<GoSBomReadingException> { read(elf(header, missingStringData)) }
    }

    @Test
    fun legacyModuleHeaderInZeroFilledMemoryIsOptional() {
        val (header, strings) = legacy(8, false)
        val bssOffset = (strings.size + 7) and -8
        header.put(24, 8, STRINGS_ADDRESS + bssOffset.toULong())
        val info = read(elf(header, strings, stringsMemorySize = bssOffset + 16))
        assertEquals("go1.17", info.version)
        assertNull(info.buildInfo)
    }

    @Test
    fun legacyStringLengthCannotWrapToASmallAllocation() {
        val (header, strings) = legacy(8, false)
        strings.put(8, 8, 0x1_0000_0007UL)
        assertFailsWith<GoSBomReadingException> { read(elf(header, strings)) }
    }

    @Test
    fun claimedFileBackedExtentDoesNotMakeTruncatedStringDataValid() {
        val blob = header(flags = 2) + uvarint(4096UL) + "short".encodeToByteArray()
        val image = elf(blob, sectionSize = 32).also {
            // Keep the selected section small, but lie about the containing
            // segment's file and memory sizes. The actual file remains tiny.
            it.put(64 + 32, 8, 8192UL)
            it.put(64 + 40, 8, 8192UL)
        }
        val failure = assertFailsWith<GoSBomReadingException> { read(image) }
        assertIs<EOFException>(failure.cause)
    }

    @Test
    fun emptyGoVersionIsNotAnIdentifiedGoExecutable() {
        assertFailsWith<SBomNotFoundException> { read(elf(inlineBlob(version = ""))) }
    }

    @Test
    fun underlyingPartialReadsStillProduceTheCompleteBuildInformation() {
        val accessor = TestAccessor(elf(inlineBlob(module = frame("path\texample.com/partial\n"))), maxRead = 7)
        ElfFile.open(accessor).use { file ->
            val info = GoSBom.readFrom(file)
            assertEquals(VERSION, info.version)
            assertEquals("example.com/partial", info.buildInfo?.path)
        }
    }

    @Test
    fun ioFailuresRetainTheirCauseAndTheNullableApiReturnsNull() {
        val accessor = TestAccessor(elf(inlineBlob()))
        ElfFile.open(accessor).use { file ->
            val cause = IOException("fixture read failure")
            accessor.failure = cause
            val failure = assertFailsWith<GoSBomReadingException> { GoSBom.readFrom(file) }
            assertSame(cause, failure.cause)
            assertNull(GoSBom.readFromOrNull(file))
        }
    }

    private fun read(bytes: ByteArray): GoSBom =
        ElfFile.open(ByteArrayDataAccessor(bytes)).use { GoSBom.readFrom(it) }

    private fun header(pointerSize: Int = 8, flags: Int = 0): ByteArray = ByteArray(32).also {
        MAGIC.copyInto(it)
        it[14] = pointerSize.toByte()
        it[15] = flags.toByte()
    }

    private fun inlineBlob(
        version: String = VERSION,
        module: ByteArray = byteArrayOf(),
        pointerSize: Int = 8,
        flags: Int = 2,
    ): ByteArray = header(pointerSize, flags) + stringBytes(version.encodeToByteArray()) + stringBytes(module)

    private fun legacy(pointerSize: Int, bigEndian: Boolean): Pair<ByteArray, ByteArray> {
        val version = "go1.17".encodeToByteArray()
        val module = frame("path\texample.com/legacy\nmod\texample.com/legacy\tv1.2.3\th1:main\n")
        val stringDataOffset = pointerSize * 4
        val strings = ByteArray(stringDataOffset + version.size + module.size)
        strings.put(0, pointerSize, STRINGS_ADDRESS + stringDataOffset.toULong(), bigEndian)
        strings.put(pointerSize, pointerSize, version.size.toULong(), bigEndian)
        strings.put(pointerSize * 2, pointerSize, STRINGS_ADDRESS + (stringDataOffset + version.size).toULong(), bigEndian)
        strings.put(pointerSize * 3, pointerSize, module.size.toULong(), bigEndian)
        version.copyInto(strings, stringDataOffset)
        module.copyInto(strings, stringDataOffset + version.size)
        val header = header(pointerSize, if (bigEndian) 1 else 0)
        header.put(16, pointerSize, STRINGS_ADDRESS, bigEndian)
        header.put(16 + pointerSize, pointerSize, STRINGS_ADDRESS + (pointerSize * 2).toULong(), bigEndian)
        return header to strings
    }

    private fun frame(text: String): ByteArray = MODULE_START + text.encodeToByteArray() + MODULE_END

    private fun stringBytes(value: ByteArray): ByteArray = uvarint(value.size.toULong()) + value

    private fun uvarint(value: ULong): ByteArray {
        var remaining = value
        val bytes = mutableListOf<Byte>()
        do {
            var next = (remaining and 0x7fUL).toInt()
            remaining = remaining shr 7
            if (remaining != 0UL) next = next or 0x80
            bytes.add(next.toByte())
        } while (remaining != 0UL)
        return bytes.toByteArray()
    }

    /** ELF64 container; the Go header independently specifies its pointer layout. */
    private fun elf(
        data: ByteArray,
        strings: ByteArray = byteArrayOf(),
        dataFlags: Int = 6,
        sectionSize: Int? = null,
        stringsMemorySize: Int = strings.size,
    ): ByteArray {
        val stringsOffset = (DATA_OFFSET + data.size + 15) and -16
        val names = "\u0000.shstrtab\u0000.go.buildinfo\u0000".encodeToByteArray()
        val namesOffset = stringsOffset + strings.size
        val sectionOffset = (namesOffset + names.size + 7) and -8
        val size = if (sectionSize == null) namesOffset else sectionOffset + 3 * 64
        val bytes = ByteArray(size)
        byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1, 1).copyInto(bytes)
        bytes.put(16, 2, 2UL) // ET_EXEC
        bytes.put(18, 2, 62UL) // EM_X86_64
        bytes.put(20, 4, 1UL)
        bytes.put(32, 8, 64UL)
        bytes.put(52, 2, 64UL)
        bytes.put(54, 2, 56UL)
        bytes.put(56, 2, if (strings.isEmpty()) 1UL else 2UL)
        bytes.put(58, 2, 64UL)
        fun segment(offset: Int, flags: Int, address: ULong, fileOffset: Int, length: Int, memorySize: Int = length) {
            bytes.put(offset, 4, 1UL) // PT_LOAD
            bytes.put(offset + 4, 4, flags.toULong())
            bytes.put(offset + 8, 8, fileOffset.toULong())
            bytes.put(offset + 16, 8, address)
            bytes.put(offset + 24, 8, address)
            bytes.put(offset + 32, 8, length.toULong())
            bytes.put(offset + 40, 8, memorySize.toULong())
            bytes.put(offset + 48, 8, 16UL)
        }
        segment(64, dataFlags, DATA_ADDRESS, DATA_OFFSET, data.size)
        data.copyInto(bytes, DATA_OFFSET)
        if (strings.isNotEmpty()) {
            segment(120, 4, STRINGS_ADDRESS, stringsOffset, strings.size, stringsMemorySize)
            strings.copyInto(bytes, stringsOffset)
        }
        if (sectionSize != null) {
            bytes.put(40, 8, sectionOffset.toULong())
            bytes.put(60, 2, 3UL)
            bytes.put(62, 2, 1UL)
            names.copyInto(bytes, namesOffset)
            val namesHeader = sectionOffset + 64
            bytes.put(namesHeader, 4, 1UL)
            bytes.put(namesHeader + 4, 4, 3UL) // SHT_STRTAB
            bytes.put(namesHeader + 24, 8, namesOffset.toULong())
            bytes.put(namesHeader + 32, 8, names.size.toULong())
            val infoHeader = sectionOffset + 128
            bytes.put(infoHeader, 4, 11UL)
            bytes.put(infoHeader + 4, 4, 1UL) // SHT_PROGBITS
            bytes.put(infoHeader + 8, 8, 3UL)
            bytes.put(infoHeader + 16, 8, DATA_ADDRESS)
            bytes.put(infoHeader + 24, 8, DATA_OFFSET.toULong())
            bytes.put(infoHeader + 32, 8, sectionSize.toULong())
            bytes.put(infoHeader + 48, 8, 16UL)
        }
        return bytes
    }

    private fun ByteArray.put(offset: Int, size: Int, value: ULong, bigEndian: Boolean = false) {
        for (index in 0 until size) {
            val shift = (if (bigEndian) size - index - 1 else index) * 8
            this[offset + index] = (value shr shift).toByte()
        }
    }

    private class TestAccessor(bytes: ByteArray, private val maxRead: Int = Int.MAX_VALUE) : DataAccessor {
        private val delegate = ByteArrayDataAccessor(bytes)
        var failure: IOException? = null
        var readEnd: Long? = null
        override val size: Long get() = delegate.size

        override fun readAtMost(pos: Long, buf: ByteArray, off: Int, len: Int): Int {
            failure?.let { throw it }
            readEnd?.let { if (pos > it || len > it - pos) throw IOException("Read beyond buildinfo section") }
            return delegate.readAtMost(pos, buf, off, minOf(len, maxRead))
        }

        override fun close() = delegate.close()
    }

    private companion object {
        const val VERSION = "go1.27.4"
        const val DATA_OFFSET = 0x100
        const val DATA_ADDRESS = 0x1000UL
        const val STRINGS_ADDRESS = 0x4000UL
        const val UNMAPPED_ADDRESS = 0x900000UL
        const val CHUNK_SIZE = 1024 * 1024
        val MAGIC = byteArrayOf(0xff.toByte()) + " Go buildinf:".encodeToByteArray()
        val MODULE_START = intArrayOf(0x30, 0x77, 0xaf, 0x0c, 0x92, 0x74, 0x08, 0x02, 0x41, 0xe1, 0xc1, 0x07, 0xe6, 0xd6, 0x18, 0xe6)
            .map { it.toByte() }.toByteArray()
        val MODULE_END = intArrayOf(0xf9, 0x32, 0x43, 0x31, 0x86, 0x18, 0x20, 0x72, 0x00, 0x82, 0x42, 0x10, 0x41, 0x16, 0xd8, 0xf2)
            .map { it.toByte() }.toByteArray()
    }
}
