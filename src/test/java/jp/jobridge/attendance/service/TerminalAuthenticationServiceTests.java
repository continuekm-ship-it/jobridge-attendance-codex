package jp.jobridge.attendance.service;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static jp.jobridge.attendance.service.TerminalAuthenticationService.Status.*;
import jp.jobridge.attendance.model.Terminal;
import jp.jobridge.attendance.repository.TerminalRepository.*;

class TerminalAuthenticationServiceTests {
    private static final long NOW=1_800_000_000_000L;
    private static final String TOKEN="AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    private static final String OTHER="AQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    private final TerminalAuthenticationService auth=new TerminalAuthenticationService();
    private Terminal row(boolean active){return new Terminal(8,"入口端末",auth.hash(TOKEN),active,NOW,NOW+TerminalAuthenticationService.LIFETIME_MS,5,active?null:NOW,active?null:5L,2);}
    @Test void qrT18HashDomainSeparated(){assertNotEquals(new QrTokenGenerator().hash(TOKEN),auth.hash(TOKEN));assertTrue(Terminal.validHash(auth.hash(TOKEN)));assertEquals(auth.hash(TOKEN),auth.hash(TOKEN));}
    @Test void qrT18RejectMalformed(){assertEquals(INVALID,auth.evaluate(row(true),TOKEN+"=",NOW).status());}
    @Test void qrT18RejectWrongToken(){assertEquals(INVALID,auth.evaluate(row(true),OTHER,NOW).status());}
    @Test void qrT19AtIssue(){assertEquals(VALID,auth.evaluate(row(true),TOKEN,NOW).status());}
    @Test void qrT19AtExpiry(){assertEquals(EXPIRED,auth.evaluate(row(true),TOKEN,NOW+TerminalAuthenticationService.LIFETIME_MS).status());}
    @Test void qrT19BeforeExpiry(){assertEquals(EXPIRING,auth.evaluate(row(true),TOKEN,NOW+TerminalAuthenticationService.LIFETIME_MS-1).status());}
    @Test void qrT20WarningBoundary(){assertEquals(EXPIRING,auth.evaluate(row(true),TOKEN,NOW+TerminalAuthenticationService.LIFETIME_MS-TerminalAuthenticationService.WARNING_MS).status());}
    @Test void qrT20BeforeWarning(){assertEquals(VALID,auth.evaluate(row(true),TOKEN,NOW+TerminalAuthenticationService.LIFETIME_MS-TerminalAuthenticationService.WARNING_MS-1).status());}
    @Test void qrT21Revoked(){assertEquals(REVOKED,auth.evaluate(row(false),TOKEN,NOW).status());}
    @Test void qrT19FutureIssue(){assertEquals(CLOCK_OR_ROW_INVALID,auth.evaluate(row(true),TOKEN,NOW-1).status());}
    @Test void preT02GenerationMismatch(){var e=auth.evaluate(row(true),TOKEN,NOW);assertTrue(auth.matchesGeneration(e,8,2));assertFalse(auth.matchesGeneration(e,8,1));assertFalse(auth.matchesGeneration(e,9,2));}
    @Test void qrT18RowShapeAndRedaction(){assertThrows(IllegalArgumentException.class,()->new Terminal(8,"入口端末",auth.hash(TOKEN),false,NOW,NOW+1,5,null,null,2));assertFalse(row(true).toString().contains(auth.hash(TOKEN)));}
    @Test void qrT74UnknownHasNoSuccessIds(){assertThrows(IllegalArgumentException.class,()->new WriteResult(Outcome.UNKNOWN,8L,1L));assertThrows(IllegalArgumentException.class,()->new WriteResult(Outcome.COMMITTED,null,null));}
}
