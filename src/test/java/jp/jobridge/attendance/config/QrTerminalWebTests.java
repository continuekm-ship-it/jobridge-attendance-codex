package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import jakarta.servlet.http.Cookie;
import java.time.*;
import java.util.*;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.repository.QrGuardRepository;
import jp.jobridge.attendance.repository.QrGuardRepository.*;
import jp.jobridge.attendance.repository.QrPunchRepository.*;
import jp.jobridge.attendance.service.*;
import jp.jobridge.attendance.service.QrRequestIdService.KeyMaterial;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy.StartupEvidence;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** QR-IMPL09: DB-free web tests of the explicitly registered terminal endpoints (QrTerminalWebConfiguration).
 * The default application context never imports it, so QrWebTests (all /punch URLs denied) stays valid. */
@SpringBootTest @AutoConfigureMockMvc @Import({QrTerminalWebConfiguration.class, QrTerminalWebTests.Fixtures.class})
class QrTerminalWebTests {
    static final long T = 7;
    static final LocalDate DAY = LocalDate.of(2026, 12, 15);
    static final long NOW = DAY.atTime(15, 0).atZone(ZoneId.of("Asia/Tokyo")).toInstant().toEpochMilli();
    static String token(int v) { byte[] b = new byte[32]; b[0] = (byte) v; return Base64.getUrlEncoder().withoutPadding().encodeToString(b); }
    static final String TERMINAL_TOKEN = token(3), QR = token(1);

    /** Same idea as QrGuardServiceTests.Fake, but the CSRF fact comes from the real request filter. */
    static final class FakeGuardDb implements QrGuardRepository {
        long now = NOW;
        QrTerminalGuard guard = new QrTerminalGuard(T, QrTerminalGuard.State.READY, null, null, null, null, NOW, 1);
        final StartupEvidence safety = new StartupEvidence(RecoverySafetyPolicy.State.NORMAL, true, true, true, true, true, true, true, true);
        final KeyMaterial key = new KeyMaterial(1, new byte[32], true);
        Stage failStage; Outcome failOutcome; boolean lostAfterCommit;
        int calls, punches, attendanceWrites;
        FinalRow finalRow;
        void reset() { now = NOW; guard = new QrTerminalGuard(T, QrTerminalGuard.State.READY, null, null, null, null, NOW, 1); failStage = null; calls = punches = attendanceWrites = 0; finalRow = null; }
        public synchronized <V> Completion<V> transact(long terminal, Stage stage, Work<V> work) {
            calls++;
            QrTerminalGuard old = guard;
            if (stage == failStage && !lostAfterCommit) return new Completion<>(failOutcome, null);
            class Tx implements Transaction {
                QrTerminalGuard next = old; Audit audit; Bundle bundle;
                public Context context() {
                    long issued = NOW - 1000;
                    Terminal t = new Terminal(T, "fixture", new TerminalAuthenticationService().hash(TERMINAL_TOKEN), true, issued,
                            issued + TerminalAuthenticationService.LIFETIME_MS, 1, null, null, 1);
                    return new Context(t, old, now, key, safety, QrRequestCsrfFact.verified());
                }
                public void transition(QrTerminalGuard expected, QrTerminalGuard n, Audit a) { assertEquals(old, expected); next = n; audit = a; }
                public Bundle preparePunch(Fence f, String raw) {
                    assertEquals(QR, raw);
                    var user = new User(1, "架空利用者", null, DAY.minusDays(1), null, UserStatus.ACTIVE, 3, 0, 0);
                    var base = new QrPunchService.Schedule(1, DAY, LocalTime.of(9, 0), LocalTime.of(17, 0), Attendance.Source.BASE);
                    var plan = new QrPunchService().plan(user, T, now, null, List.of(), base);
                    var saved = plan.after(99);
                    return new Bundle(f, plan, saved, plan.resultCandidate(saved), now, f.processingGuardVersion() + 1);
                }
                public void savePunch(QrTerminalGuard expected, QrTerminalGuard n, Bundle b) { transition(expected, n, Audit.RESULT_READY); bundle = b; }
                public FinalRow findFinal(String id) { return finalRow != null && id.equals(finalRow.requestId()) ? finalRow : null; }
                public Reconciliation reconciliation() { return new Reconciliation(1, old.version(), true, true, true, true, true, true, true); }
            }
            Tx tx = new Tx(); V value = work.run(tx);
            if (value == null) return new Completion<>(Outcome.NOT_STARTED, null);
            if (tx.audit != null) guard = tx.next;
            if (tx.bundle != null) { punches++; attendanceWrites++; var b = tx.bundle;
                finalRow = new FinalRow(T, 1, b.fence().requestId(), b.fence().fingerprint(), b.result()); }
            if (stage == failStage && lostAfterCommit) return new Completion<>(Outcome.UNKNOWN, null);
            return new Completion<>(Outcome.COMMITTED, value);
        }
    }

    @TestConfiguration static class Fixtures {
        @Bean FakeGuardDb fakeGuardDb() { return new FakeGuardDb(); }
        @Bean QrGuardService qrGuardService(FakeGuardDb db) { return new QrGuardService(db); }
    }

    @Autowired MockMvc mvc; @Autowired FakeGuardDb db; @Autowired QrTerminalWebHandler handler;

    @BeforeEach void clean() { db.reset(); }

    static Cookie cookie() { return new Cookie(QrTerminalWebHandler.COOKIE, T + "." + TERMINAL_TOKEN); }
    static MockHttpServletRequestBuilder post0(String path) { return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path); }
    MockHttpServletRequestBuilder ok(String path) { return post0(path).cookie(cookie()).with(csrf()); }

    @Test void fullFlowReserveExecuteAckWithThreeSecondRule() throws Exception {
        var res = mvc.perform(ok("/punch/request-id").param("qr", QR)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String id = res.replaceAll(".*\"requestId\":\"([^\"]+)\".*", "$1");
        String version = res.replaceAll(".*\"version\":(\\d+).*", "$1");
        mvc.perform(ok("/punch").param("qr", QR).param("requestId", id).param("version", version))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RESULT")).andExpect(jsonPath("$.ack").value(true))
                .andExpect(jsonPath("$.view.heading").value("通所開始")).andExpect(jsonPath("$.view.name").value("架空利用者"));
        assertEquals(1, db.punches);
        mvc.perform(ok("/punch/ack")).andExpect(status().isConflict()); // 0 ms after display
        assertEquals(QrTerminalGuard.State.RESULT_READY, db.guard.state());
        db.now += 2999;
        mvc.perform(ok("/punch/ack")).andExpect(status().isConflict());
        db.now += 1;
        mvc.perform(ok("/punch/ack")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("READY"));
        assertEquals(QrTerminalGuard.State.READY, db.guard.state());
        mvc.perform(ok("/punch/ack")).andExpect(status().isConflict()); // no receipt any more
    }

    @Test void lostPunchResponseIsConfirmedByOneReadOnlyLookup() throws Exception {
        var res = mvc.perform(ok("/punch/request-id").param("qr", QR)).andReturn().getResponse().getContentAsString();
        String id = res.replaceAll(".*\"requestId\":\"([^\"]+)\".*", "$1");
        String version = res.replaceAll(".*\"version\":(\\d+).*", "$1");
        db.failStage = Stage.PUNCH; db.failOutcome = Outcome.UNKNOWN; db.lostAfterCommit = true;
        mvc.perform(ok("/punch").param("qr", QR).param("requestId", id).param("version", version))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.status").value("UNCONFIRMED"))
                .andExpect(jsonPath("$.view.heading").value("結果未確認")).andExpect(jsonPath("$.ack").value(false));
        db.failStage = null;
        int before = db.punches;
        mvc.perform(ok("/punch/result").param("qr", QR).param("requestId", id))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RESULT")).andExpect(jsonPath("$.ack").value(true));
        assertEquals(before, db.punches); // lookup never executes
    }

    @Test void postWithoutCsrfTokenIsRefusedBeforeAnyServiceCall() throws Exception {
        mvc.perform(post0("/punch/request-id").cookie(cookie()).param("qr", QR)).andExpect(status().isForbidden());
        mvc.perform(post0("/punch/ack").cookie(cookie())).andExpect(status().isForbidden());
        mvc.perform(post0("/punch/enroll").param("terminalId", "7").param("token", TERMINAL_TOKEN)).andExpect(status().isForbidden());
        assertEquals(0, db.calls);
    }

    @Test void missingOrMalformedCookieAndQrAreDeniedWithoutServiceCall() throws Exception {
        mvc.perform(post0("/punch/request-id").with(csrf()).param("qr", QR)).andExpect(status().isForbidden());
        mvc.perform(post0("/punch/request-id").with(csrf()).cookie(new Cookie(QrTerminalWebHandler.COOKIE, "x.y")).param("qr", QR)).andExpect(status().isForbidden());
        mvc.perform(post0("/punch/request-id").with(csrf()).cookie(new Cookie(QrTerminalWebHandler.COOKIE, "0." + TERMINAL_TOKEN)).param("qr", QR)).andExpect(status().isForbidden());
        mvc.perform(ok("/punch/request-id").param("qr", "not-a-token")).andExpect(status().isForbidden());
        mvc.perform(ok("/punch/request-id")).andExpect(status().isForbidden());
        mvc.perform(ok("/punch").param("qr", QR).param("requestId", "x").param("version", "1x")).andExpect(status().isForbidden());
        assertEquals(0, db.calls);
    }

    @Test void wrongTerminalTokenIsDeniedByTheGuardServiceWithoutDetail() throws Exception {
        var bad = new Cookie(QrTerminalWebHandler.COOKIE, T + "." + token(9));
        mvc.perform(post0("/punch/request-id").with(csrf()).cookie(bad).param("qr", QR))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.status").value("DENIED"));
        assertEquals(0, db.punches);
        assertEquals(QrTerminalGuard.State.READY, db.guard.state());
    }

    @Test void enrollSetsHttpOnlyStrictCookieAndNeverEchoesTheToken() throws Exception {
        var r = mvc.perform(post0("/punch/enroll").with(csrf()).param("terminalId", "7").param("token", TERMINAL_TOKEN))
                .andExpect(status().isSeeOther()).andExpect(header().string("Location", "/punch")).andReturn().getResponse();
        String set = r.getHeader("Set-Cookie");
        assertNotNull(set);
        assertTrue(set.startsWith(QrTerminalWebHandler.COOKIE + "=7." + TERMINAL_TOKEN));
        assertTrue(set.contains("HttpOnly") && set.contains("SameSite=Strict") && set.contains("Path=/punch"));
        assertFalse(r.getContentAsString().contains(TERMINAL_TOKEN));
        mvc.perform(post0("/punch/enroll").with(csrf()).param("terminalId", "7").param("token", "short")).andExpect(status().isForbidden());
        mvc.perform(post0("/punch/enroll").with(csrf()).param("terminalId", "-1").param("token", TERMINAL_TOKEN)).andExpect(status().isForbidden());
    }

    @Test void pageShowsEnrollmentFormOrScannerAndNeverTheToken() throws Exception {
        String anonymous = mvc.perform(get("/punch")).andExpect(status().isOk()).andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andReturn().getResponse().getContentAsString();
        assertTrue(anonymous.contains("name=\"terminalId\"") && anonymous.contains("name=\"token\"") && !anonymous.contains("qr-punch.js"));
        assertTrue(anonymous.contains("name=\"csrf-token\""));
        String enrolled = mvc.perform(get("/punch").cookie(cookie())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertTrue(enrolled.contains("id=\"qr\"") && enrolled.contains("/punch/qr-punch.js"));
        assertFalse(enrolled.contains(TERMINAL_TOKEN));
        assertEquals(0, db.calls); // rendering a page never touches the guard
    }

    @Test void scriptIsServedAndOtherUrlsStayDenied() throws Exception {
        mvc.perform(get("/punch/qr-punch.js")).andExpect(status().isOk());
        mvc.perform(get("/users")).andExpect(status().isUnauthorized());
        mvc.perform(get("/admin/terminals")).andExpect(status().isUnauthorized());
    }
}
