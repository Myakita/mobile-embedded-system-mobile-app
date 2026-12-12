package com.example.mobile_embedded_system.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DeviceSerialTest {

    @Test
    public void parsesPlainDecimalWithinUint32() {
        assertEquals(Long.valueOf(99881100L), DeviceSerial.parse("99881100"));
        assertEquals(Long.valueOf(0L), DeviceSerial.parse("0"));
        assertEquals(Long.valueOf(4294967295L), DeviceSerial.parse("4294967295"));
        assertEquals("пробелы по краям срезаются", Long.valueOf(42L), DeviceSerial.parse("  42 "));
    }

    @Test
    public void rejectsEverythingElse() {
        assertNull("больше uint32", DeviceSerial.parse("4294967296"));
        assertNull("слишком длинный ввод", DeviceSerial.parse("99999999999999999999"));
        assertNull("минус", DeviceSerial.parse("-1"));
        assertNull("плюс", DeviceSerial.parse("+5"));
        assertNull("шестнадцатеричная запись", DeviceSerial.parse("0x10"));
        assertNull("дробное", DeviceSerial.parse("1.5"));
        assertNull("пробел внутри", DeviceSerial.parse("12 34"));
        assertNull("пусто", DeviceSerial.parse(""));
        assertNull("только пробелы", DeviceSerial.parse("   "));
        assertNull("null", DeviceSerial.parse(null));
        assertNull("буквы", DeviceSerial.parse("abc"));
    }

    @Test
    public void isValidMatchesUint32Range() {
        assertTrue(DeviceSerial.isValid(0L));
        assertTrue(DeviceSerial.isValid(DeviceSerial.MAX));
        assertFalse(DeviceSerial.isValid(-1L));
        assertFalse(DeviceSerial.isValid(DeviceSerial.MAX + 1));
    }
}
