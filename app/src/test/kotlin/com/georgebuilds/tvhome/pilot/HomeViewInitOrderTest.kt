package com.georgebuilds.tvhome.pilot

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.DataInputStream

/**
 * Verifies compiled constructor bytecode initialization order for platform View subclasses that
 * invoke helper methods during property initialization.
 *
 * Regression guard for the PR #34 launch crash where `HomeView.title = text(...)` read
 * `currentAppearance.font` before `currentAppearance` had been initialized.
 */
class HomeViewInitOrderTest {
    @Test
    fun homeViewInitializesAppearanceAndPaletteBeforeTextHelpers() {
        val events = constructorEvents(HomeView::class.java, "(Landroid/content/Context;)V")

        val paletteWrite = events.indexOf("PUTFIELD:palette")
        val appearanceWrite = events.indexOf("PUTFIELD:currentAppearance")
        val firstTextCall = events.indexOfFirst {
            it == "INVOKESPECIAL:text" || it == "INVOKESTATIC:text\$default"
        }
        val titleWrite = events.indexOf("PUTFIELD:title")
        val hintWrite = events.indexOf("PUTFIELD:hint")
        val sectionHeaderWrite = events.indexOf("PUTFIELD:sectionHeader")
        val counterWrite = events.indexOf("PUTFIELD:counter")

        assertTrue("Expected palette PUTFIELD in HomeView.<init>: $events", paletteWrite >= 0)
        assertTrue("Expected currentAppearance PUTFIELD in HomeView.<init>: $events", appearanceWrite >= 0)
        assertTrue("Expected text() call in HomeView.<init>: $events", firstTextCall >= 0)
        assertTrue(
            "currentAppearance must be initialized before text() is called (appearance=$appearanceWrite, text=$firstTextCall)",
            appearanceWrite < firstTextCall,
        )
        assertTrue(
            "palette must be initialized before text() is called (palette=$paletteWrite, text=$firstTextCall)",
            paletteWrite < firstTextCall,
        )
        assertTrue("currentAppearance must precede title", appearanceWrite < titleWrite)
        assertTrue("currentAppearance must precede hint", appearanceWrite < hintWrite)
        assertTrue("currentAppearance must precede sectionHeader", appearanceWrite < sectionHeaderWrite)
        assertTrue("currentAppearance must precede counter", appearanceWrite < counterWrite)
    }

    @Test
    fun ambientGlanceViewInitializesPaletteAndFontBeforeChildViews() {
        val events = constructorEvents(AmbientGlanceView::class.java, "(Landroid/content/Context;)V")

        val paletteWrite = events.indexOf("PUTFIELD:palette")
        val fontWrite = events.indexOf("PUTFIELD:currentFont")
        val stageWrite = events.indexOf("PUTFIELD:stage")
        val clockWrite = events.indexOf("PUTFIELD:clockView")

        assertTrue("Expected palette PUTFIELD in AmbientGlanceView.<init>", paletteWrite >= 0)
        assertTrue("Expected currentFont PUTFIELD in AmbientGlanceView.<init>", fontWrite >= 0)
        assertTrue("palette must precede stage", paletteWrite < stageWrite)
        assertTrue("currentFont must precede clockView", fontWrite < clockWrite)
    }

    private fun constructorEvents(clazz: Class<*>, descriptor: String): List<String> {
        val resource = "${clazz.simpleName}.class"
        val bytes = clazz.getResourceAsStream(resource)?.use { it.readBytes() }
        assertNotNull("Could not load classfile resource $resource", bytes)
        val input = DataInputStream(ByteArrayInputStream(bytes!!))

        check(input.readInt() == 0xCAFEBABE.toInt()) { "Invalid classfile magic" }
        input.readUnsignedShort() // minor
        input.readUnsignedShort() // major

        val cpCount = input.readUnsignedShort()
        val utf8 = arrayOfNulls<String>(cpCount)
        val nameAndTypeName = IntArray(cpCount)
        val refNameAndType = IntArray(cpCount)

        var idx = 1
        while (idx < cpCount) {
            when (val tag = input.readUnsignedByte()) {
                1 -> utf8[idx] = input.readUTF()
                3, 4 -> input.readInt()
                5, 6 -> {
                    input.readLong()
                    idx++
                }
                7, 8, 16, 19, 20 -> input.readUnsignedShort()
                9, 10, 11 -> {
                    input.readUnsignedShort() // class_index
                    refNameAndType[idx] = input.readUnsignedShort()
                }
                12 -> {
                    nameAndTypeName[idx] = input.readUnsignedShort()
                    input.readUnsignedShort() // descriptor_index
                }
                15 -> {
                    input.readUnsignedByte()
                    input.readUnsignedShort()
                }
                17, 18 -> {
                    input.readUnsignedShort()
                    input.readUnsignedShort()
                }
                else -> error("Unsupported constant pool tag: $tag")
            }
            idx++
        }

        fun memberName(cpIndex: Int): String = utf8[nameAndTypeName[refNameAndType[cpIndex]]].orEmpty()

        input.readUnsignedShort() // access_flags
        input.readUnsignedShort() // this_class
        input.readUnsignedShort() // super_class

        val interfacesCount = input.readUnsignedShort()
        repeat(interfacesCount) { input.readUnsignedShort() }

        val fieldsCount = input.readUnsignedShort()
        repeat(fieldsCount) {
            input.readUnsignedShort() // access_flags
            input.readUnsignedShort() // name_index
            input.readUnsignedShort() // descriptor_index
            skipAttributes(input)
        }

        val methodsCount = input.readUnsignedShort()
        repeat(methodsCount) {
            input.readUnsignedShort() // access_flags
            val name = utf8[input.readUnsignedShort()]
            val desc = utf8[input.readUnsignedShort()]
            val attrCount = input.readUnsignedShort()
            var code: ByteArray? = null
            repeat(attrCount) {
                val attrName = utf8[input.readUnsignedShort()]
                val attrLen = input.readInt()
                if (name == "<init>" && desc == descriptor && attrName == "Code") {
                    val attrBytes = ByteArray(attrLen)
                    input.readFully(attrBytes)
                    val codeIn = DataInputStream(ByteArrayInputStream(attrBytes))
                    codeIn.readUnsignedShort() // max_stack
                    codeIn.readUnsignedShort() // max_locals
                    val codeLen = codeIn.readInt()
                    code = ByteArray(codeLen).also { codeIn.readFully(it) }
                } else {
                    skipFully(input, attrLen)
                }
            }
            if (code != null) {
                return decodeEvents(code, ::memberName)
            }
        }
        error("Constructor $descriptor not found in ${clazz.name}")
    }

    private fun decodeEvents(code: ByteArray, memberName: (Int) -> String): List<String> {
        val events = mutableListOf<String>()
        var pc = 0
        while (pc < code.size) {
            val op = code[pc].toInt() and 0xFF
            when (op) {
                0xB5 -> { // putfield
                    val cp = ((code[pc + 1].toInt() and 0xFF) shl 8) or (code[pc + 2].toInt() and 0xFF)
                    events += "PUTFIELD:${memberName(cp)}"
                    pc += 3
                }
                0xB7 -> { // invokespecial
                    val cp = ((code[pc + 1].toInt() and 0xFF) shl 8) or (code[pc + 2].toInt() and 0xFF)
                    events += "INVOKESPECIAL:${memberName(cp)}"
                    pc += 3
                }
                0xB8 -> { // invokestatic
                    val cp = ((code[pc + 1].toInt() and 0xFF) shl 8) or (code[pc + 2].toInt() and 0xFF)
                    events += "INVOKESTATIC:${memberName(cp)}"
                    pc += 3
                }
                0xAA -> { // tableswitch
                    val pad = (4 - ((pc + 1) % 4)) % 4
                    val base = pc + 1 + pad
                    val low = readIntBE(code, base + 4)
                    val high = readIntBE(code, base + 8)
                    pc = base + 12 + (high - low + 1) * 4
                }
                0xAB -> { // lookupswitch
                    val pad = (4 - ((pc + 1) % 4)) % 4
                    val base = pc + 1 + pad
                    val npairs = readIntBE(code, base + 4)
                    pc = base + 8 + npairs * 8
                }
                0xC4 -> { // wide
                    val sub = code[pc + 1].toInt() and 0xFF
                    pc += if (sub == 0x84) 6 else 4
                }
                else -> pc += instructionLength(op)
            }
        }
        return events
    }

    private fun instructionLength(op: Int): Int = when (op) {
        0x10, 0x12, 0x15, 0x16, 0x17, 0x18, 0x19, 0x36, 0x37, 0x38, 0x39, 0x3A, 0xA9, 0xBC -> 2
        0x11, 0x13, 0x14, 0x84, 0x99, 0x9A, 0x9B, 0x9C, 0x9D, 0x9E, 0x9F, 0xA0, 0xA1, 0xA2, 0xA3,
        0xA4, 0xA5, 0xA6, 0xA7, 0xA8, 0xB2, 0xB3, 0xB4, 0xB5, 0xB6, 0xB7, 0xB8, 0xBB, 0xBD, 0xC0,
        0xC1, 0xC6, 0xC7,
        -> 3
        0xC5 -> 4
        0xB9, 0xBA, 0xC8, 0xC9 -> 5
        else -> 1
    }

    private fun readIntBE(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    private fun skipAttributes(input: DataInputStream) {
        val count = input.readUnsignedShort()
        repeat(count) {
            input.readUnsignedShort()
            skipFully(input, input.readInt())
        }
    }

    private fun skipFully(input: DataInputStream, count: Int) {
        var remaining = count
        while (remaining > 0) {
            val skipped = input.skipBytes(remaining)
            check(skipped > 0) { "Unexpected EOF while skipping $remaining bytes" }
            remaining -= skipped
        }
    }
}
