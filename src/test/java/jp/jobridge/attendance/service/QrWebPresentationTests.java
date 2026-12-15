package jp.jobridge.attendance.service;
import java.time.Instant;
import jp.jobridge.attendance.dto.QrPunchResult;
import jp.jobridge.attendance.model.Terminal;
import jp.jobridge.attendance.repository.QrPunchRepository.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class QrWebPresentationTests {
    private final QrWebPresentation view=new QrWebPresentation();
    private static final long NOW=Instant.parse("2026-12-15T15:00:00Z").toEpochMilli();
    private static final long END=NOW+TerminalAuthenticationService.LIFETIME_MS;
    private static QrPunchResult success(QrPunchResult.Type type){return new QrPunchResult(QrPunchResult.Code.SUCCESS,type,1L,2L,NOW/1000,"架空利用者");}
    private static WriteResult write(QrPunchResult r){return new WriteResult(Outcome.COMMITTED,r);}
    private static Terminal terminal(boolean active){return new Terminal(1,"架空端末","a".repeat(64),active,NOW,END,1,active?null:NOW,active?null:1L,1);}
    @Test void stoppedByDefault(){assertEquals("受付停止中",view.stopped().heading());}
    @Test void qrT77CheckInJst(){var v=view.fromWrite(write(success(QrPunchResult.Type.CHECK_IN)));assertEquals("通所開始",v.heading());assertEquals("架空利用者",v.name());assertEquals("2026/12/16 00:00:00",v.time());}
    @Test void qrT77CheckOut(){assertEquals("退所",view.fromWrite(write(success(QrPunchResult.Type.CHECK_OUT))).heading());}
    @Test void qrT34AllRejections(){for(var code:QrPunchResult.Code.values())if(code!=QrPunchResult.Code.SUCCESS){var v=view.fromWrite(write(QrPunchResult.reject(code,code==QrPunchResult.Code.INVALID_QR?null:1L)));assertEquals("打刻受付不可",v.heading());assertEquals("",v.name());assertEquals("",v.time());}}
    @Test void qrT74Unknown(){assertEquals("結果未確認",view.fromWrite(new WriteResult(Outcome.UNKNOWN,null)).heading());}
    @Test void qrT74Rollback(){assertEquals("保存されませんでした",view.fromWrite(new WriteResult(Outcome.ROLLED_BACK,null)).heading());}
    @Test void qrT74NotStarted(){assertEquals("処理未開始",view.fromWrite(new WriteResult(Outcome.NOT_STARTED,null)).heading());}
    @Test void qrT75MissingWrite(){assertEquals("結果未確認",view.fromWrite(null).heading());}
    @Test void qrT75Found(){assertEquals("退所",view.fromLookup(new LookupResult(LookupState.FOUND,success(QrPunchResult.Type.CHECK_OUT))).heading());}
    @Test void qrT75NotFound(){var v=view.fromLookup(new LookupResult(LookupState.NOT_FOUND,null));assertEquals("結果未確認",v.heading());assertTrue(v.message().contains("再打刻せず"));}
    @Test void qrT75DeniedMismatchUnavailable(){for(var s:java.util.List.of(LookupState.MISMATCH,LookupState.DENIED,LookupState.UNAVAILABLE))assertEquals("結果未確認",view.fromLookup(new LookupResult(s,null)).heading());assertEquals("結果未確認",view.fromLookup(null).heading());}
    @Test void invalidEpochStops(){var r=new QrPunchResult(QrPunchResult.Code.SUCCESS,QrPunchResult.Type.CHECK_IN,1L,2L,Long.MAX_VALUE,"架空");assertEquals("結果未確認",view.fromWrite(write(r)).heading());}
    @Test void qrT20WarningBoundary(){assertEquals("資格期限内",view.terminal(terminal(true),END-TerminalAuthenticationService.WARNING_MS-1).status());assertEquals("期限警告",view.terminal(terminal(true),END-TerminalAuthenticationService.WARNING_MS).status());}
    @Test void qrT19Expired(){assertEquals("期限切れ",view.terminal(terminal(true),END).status());}
    @Test void qrT21Revoked(){assertEquals("失効",view.terminal(terminal(false),NOW).status());}
    @Test void unknownTerminalClock(){assertEquals("未確認",view.terminal(null,NOW).status());assertEquals("未確認",view.terminal(terminal(true),null).status());assertEquals("未確認",view.terminal(terminal(true),NOW-1).status());}
    @Test void credentialStates(){assertEquals("未確認",view.credential(null));assertEquals("未確認",view.credential(QrWebPresentation.CredentialState.UNKNOWN));assertEquals("有効資格あり",view.credential(QrWebPresentation.CredentialState.ACTIVE));assertEquals("有効資格なし",view.credential(QrWebPresentation.CredentialState.INACTIVE));}
    @Test void qrT78Redaction(){assertFalse(view.fromWrite(write(success(QrPunchResult.Type.CHECK_IN))).toString().contains("架空利用者"));assertFalse(view.terminal(terminal(true),NOW).toString().contains("架空端末"));}
}
