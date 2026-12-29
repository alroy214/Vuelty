package com.vuelty.travel;
import org.junit.Test;
public final class XlsxLiteralWorkbookTest {
    @Test public void updatesKeepUnrelatedFormulasAndStyles()throws Exception{
        XlsxLiteralWorkbookFixture.sameShapeRoundTripPreservesHumanParts();
    }
    @Test public void plainRowsResizeSafely()throws Exception{
        XlsxLiteralWorkbookFixture.safePlainAppendAndRemoval();
    }
    @Test public void unsafeContainersAreRejected()throws Exception{
        XlsxLiteralWorkbookFixture.rejectsUnsafeFormats();
    }
}
