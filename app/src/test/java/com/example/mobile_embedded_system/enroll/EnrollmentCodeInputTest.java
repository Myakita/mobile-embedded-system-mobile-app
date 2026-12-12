package com.example.mobile_embedded_system.enroll;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.After;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class EnrollmentCodeInputTest {

    private static final String CODE = "MES2.AitsLoqFh9yFMICpu59dEPprad2m0A1hqz_UL0WX-9bAq";

    @After
    public void reset() {
        EnrollmentCodeInput.detach();
        EnrollmentCodeInput.clear();
    }

    @Test
    public void aBareCodeIsReturnedAsIs() {
        assertEquals(CODE, EnrollmentCodeInput.extract(CODE));
        assertEquals("MES1.abc", EnrollmentCodeInput.extract("MES1.abc"));
    }

    @Test
    public void whitespaceAndLineBreaksFromAChatOrTheClipboardAreDropped() {
        assertEquals(CODE, EnrollmentCodeInput.extract("  " + CODE.substring(0, 20) + "\n" + CODE.substring(20) + "\r\n"));
    }

    @Test
    public void aLinkYieldsItsCode() {
        assertEquals(CODE, EnrollmentCodeInput.extract(EnrollmentCodeInput.linkFor(CODE)));
        assertEquals(CODE, EnrollmentCodeInput.extract("mes://enroll?x=1&code=" + CODE + "&y=2#frag"));
        assertEquals(CODE, EnrollmentCodeInput.extract("MES://enroll?code=" + CODE));
    }

    @Test
    public void textThatIsNotACodeIsRejected() {
        assertNull(EnrollmentCodeInput.extract(null));
        assertNull(EnrollmentCodeInput.extract(""));
        assertNull(EnrollmentCodeInput.extract("hello world"));
        assertNull(EnrollmentCodeInput.extract("MES3.abc"));
        assertNull(EnrollmentCodeInput.extract("xMES2.abc"));
    }

    @Test
    public void aLinkToAnotherHostOrWithoutACodeIsRejected() {
        assertNull(EnrollmentCodeInput.extract("mes://other?code=" + CODE));
        assertNull(EnrollmentCodeInput.extract("mes://enroll"));
        assertNull(EnrollmentCodeInput.extract("mes://enroll?token=" + CODE));
        assertNull(EnrollmentCodeInput.extract("https://enroll?code=" + CODE));
        assertNull(EnrollmentCodeInput.extract("mes://enroll?code=notacode"));
    }

    @Test
    public void aCodeOfferedBeforeTheScreenOpensIsHandedOverOnce() {
        EnrollmentCodeInput.offer(CODE);
        List<String> got = new ArrayList<>();
        EnrollmentCodeInput.attach(got::add);
        assertEquals(1, got.size());
        EnrollmentCodeInput.detach();
        EnrollmentCodeInput.attach(got::add);
        assertEquals("a second screen must not get the same code again", 1, got.size());
    }

    @Test
    public void aCodeOfferedWhileTheScreenIsOpenGoesStraightToIt() {
        List<String> got = new ArrayList<>();
        EnrollmentCodeInput.attach(got::add);
        EnrollmentCodeInput.offer(CODE);
        assertEquals(1, got.size());
        assertEquals(CODE, got.get(0));
    }

    @Test
    public void anEnrolledAppDropsAWaitingCode() {
        EnrollmentCodeInput.offer(CODE);
        EnrollmentCodeInput.clear();
        List<String> got = new ArrayList<>();
        EnrollmentCodeInput.attach(got::add);
        assertEquals(0, got.size());
    }
}
