package jp.jobridge.attendance.service;

import java.util.Objects;
import jp.jobridge.attendance.dto.QrPunchResult;
import jp.jobridge.attendance.model.QrTerminalGuard;
import jp.jobridge.attendance.model.QrTerminalGuard.State;
import jp.jobridge.attendance.repository.QrGuardRepository;
import jp.jobridge.attendance.repository.QrGuardRepository.*;
import jp.jobridge.attendance.repository.QrPunchRepository.*;
import jp.jobridge.attendance.service.QrRequestIdService.*;

/** DB-free orchestration; no Spring bean, HTTP endpoint, live key or adapter.
 * No automatic retry/recovery. Unknown write locally fences *all* subsequent writes;
 * restart requires verified external continuity/reconciliation (adapter responsibility).
 * Execution right is private to a single synchronous invocation after confirmed CLAIM.
 */
public final class QrGuardService {
    private final QrGuardRepository repository;
    private final QrRequestIdService ids = new QrRequestIdService();
    private final QrRequestFingerprint fingerprints = new QrRequestFingerprint();
    private final TerminalAuthenticationService auth = new TerminalAuthenticationService();
    private boolean writeFenced;
    public QrGuardService(QrGuardRepository repository) { this.repository = Objects.requireNonNull(repository); }
    public record Reservation(String requestId, long version) {
        @Override public String toString() { return "QrReservation[REDACTED]"; }
    }
    /** Opaque in-memory receipt. Not an HTTP credential; wiring must bind to authenticated display. */
    public static final class Receipt {
        private final QrGuardService owner;
        private final FinalRow row;
        private final long version, displayedFrom;
        private Receipt(QrGuardService owner, FinalRow row, long version, long displayedFrom) {
            this.owner=owner; this.row=row; this.version=version; this.displayedFrom=displayedFrom;
        }
        @Override public String toString() { return "QrReceipt[REDACTED]"; }
    }
    public record Display(QrPunchResult result, Receipt receipt) {
        @Override public String toString() { return "QrDisplay[REDACTED]"; }
    }
    public synchronized boolean writeFenced() { return writeFenced; }
    private <T> T run(long terminal, Stage stage, Work<T> work) {
        if (terminal <= 0 || writeFenced && stage != Stage.LOOKUP) return null;
        try {
            Completion<T> r = repository.transact(terminal, stage, work);
            if (r == null || r.outcome() == Outcome.UNKNOWN) {
                if (stage != Stage.LOOKUP) writeFenced = true;
                return null;
            }
            return r.outcome() == Outcome.COMMITTED ? r.value() : null;
        } catch (RuntimeException ex) {
            if (stage != Stage.LOOKUP) writeFenced = true;
            return null;
        }
    }
    private boolean authenticated(Context c, long terminal, String token, boolean write) {
        return QrGuardPolicy.safe(c, terminal) && (!write || c.verifiedPostCsrf())
                && auth.matchesGeneration(auth.evaluate(c.terminal(),token,c.now()),terminal,c.terminal().version());
    }
    private boolean signed(Context c, String id, Purpose purpose) {
        return ids.verify(id,c.terminal().id(),c.terminal().version(),c.now(),purpose,c.key())
                == Validation.VALID_FORMAT_SIGNATURE_AND_AGE;
    }
    public synchronized Reservation reserve(long terminal, String token, String rawQr) {
        if (!new QrTokenGenerator().validateFormat(rawQr)) return null;
        return run(terminal,Stage.RESERVE,tx -> {
            Context c=tx.context();
            if (!authenticated(c,terminal,token,true) || c.guard().state()!=State.READY) return null;
            String id=ids.issue(terminal,c.terminal().version(),c.now(),c.key());
            QrTerminalGuard next=QrGuardPolicy.reserve(c.guard(),id,fingerprints.compute(terminal,id,rawQr),c.now());
            tx.transition(c.guard(),next,Audit.RESERVED);
            return new Reservation(id,next.version());
        });
    }
    public synchronized Display execute(long terminal, String token, String id, String rawQr, long reservationVersion) {
        if (terminal<=0 || !ids.validateFormat(id) || !new QrTokenGenerator().validateFormat(rawQr)) return null;
        String fp=fingerprints.compute(terminal,id,rawQr);
        Fence right=run(terminal,Stage.CLAIM,tx -> {
            Context c=tx.context();
            if (!authenticated(c,terminal,token,true) || !signed(c,id,Purpose.NEW_REQUEST)
                    || !QrGuardPolicy.matches(c.guard(),State.RESERVED,reservationVersion,id,fp)
                    || !QrGuardPolicy.withinNew(c.guard(),c.now())) return null;
            QrTerminalGuard next=QrGuardPolicy.process(c.guard(),c.now());
            tx.transition(c.guard(),next,Audit.PROCESSING);
            return new Fence(terminal,c.terminal().version(),next.version(),id,fp);
        });
        if (right == null) return null;
        // Private, one use: no API to resume PROCESSING from a row after crash.
        QrPunchResult committed=run(terminal,Stage.PUNCH,tx -> {
            Context c=tx.context();
            if (!processing(c,terminal,token,right)) return null;
            Bundle b=tx.preparePunch(right,rawQr);
            Context latest=tx.context(); // after all business locks are acquired
            if (!processing(latest,terminal,token,right) || b==null || !right.equals(b.fence())
                    || b.plan().operationEpochMs()!=latest.now()) return null;
            QrTerminalGuard next=QrGuardPolicy.result(latest.guard(),latest.now());
            if (b.resultGuardVersion()!=next.version()) return null;
            tx.savePunch(latest.guard(),next,b);
            // Display time must be read after commit, never TX-B timestamp.
            return b.result();
        });
        if (committed == null) return null;
        Display display=lookup(terminal,token,id,rawQr);
        return display!=null && committed.equals(display.result()) ? display : null;
    }
    private boolean processing(Context c,long terminal,String token,Fence right) {
        return authenticated(c,terminal,token,true) && c.terminal().version()==right.terminalVersion()
                && signed(c,right.requestId(),Purpose.NEW_REQUEST)
                && QrGuardPolicy.matches(c.guard(),State.PROCESSING,right.processingGuardVersion(),right.requestId(),right.fingerprint())
                && QrGuardPolicy.withinNew(c.guard(),c.now());
    }
    private boolean rowMatches(FinalRow r, Context c, String id, String fp) {
        return r!=null && r.result()!=null && r.terminalId()==c.terminal().id()
                && r.terminalVersion()==c.terminal().version() && id.equals(r.requestId()) && fp.equals(r.fingerprint());
    }
    /** Read only, at most one transaction per call. No fallback to execute. */
    public synchronized Display lookup(long terminal,String token,String id,String rawQr) {
        if (terminal<=0 || !ids.validateFormat(id) || !new QrTokenGenerator().validateFormat(rawQr)) return null;
        String fp=fingerprints.compute(terminal,id,rawQr);
        return run(terminal,Stage.LOOKUP,tx -> {
            Context c=tx.context();
            if (!authenticated(c,terminal,token,false) || !signed(c,id,Purpose.FINAL_RESULT_LOOKUP)) return null;
            FinalRow row=tx.findFinal(id);
            if (!rowMatches(row,c,id,fp)) return null;
            Receipt receipt=QrGuardPolicy.matches(c.guard(),State.RESULT_READY,c.guard().version(),id,fp)
                    ? new Receipt(this,row,c.guard().version(),c.now()) : null;
            return new Display(row.result(),receipt);
        });
    }
    /** Caller must additionally ensure actual display for >=3s and no acceptance until ACK commit.
     * Trusted time check is a lower bound, NOT proof of browser rendering. */
    public synchronized boolean acknowledge(long terminal,String token,Receipt receipt) {
        if (receipt==null || receipt.owner!=this || receipt.row.terminalId()!=terminal) return false;
        Boolean ok=run(terminal,Stage.ACK,tx -> {
            Context c=tx.context(); FinalRow r=receipt.row;
            if (!authenticated(c,terminal,token,true) || !signed(c,r.requestId(),Purpose.FINAL_RESULT_LOOKUP)
                    || c.now()<receipt.displayedFrom || c.now()-receipt.displayedFrom<3000
                    || !QrGuardPolicy.matches(c.guard(),State.RESULT_READY,receipt.version,r.requestId(),r.fingerprint())
                    || !rowMatches(r,c,r.requestId(),r.fingerprint()) || !r.equals(tx.findFinal(r.requestId()))) return null;
            tx.transition(c.guard(),QrGuardPolicy.release(c.guard(),c.now()),Audit.ACKNOWLEDGED);
            return Boolean.TRUE;
        });
        return Boolean.TRUE.equals(ok);
    }
    /** Manager authorization and reason are supplied only by trusted adapter, not external boolean args.
     * External recovery state must already permit normal operation; this cannot resume a restored system. */
    public synchronized boolean reconcile(long terminal,long expectedVersion) {
        Boolean ok=run(terminal,Stage.RECONCILE,tx -> {
            Context c=tx.context();
            if (!QrGuardPolicy.safe(c,terminal) || !c.verifiedPostCsrf() || c.guard().state()==State.READY
                    || c.guard().version()!=expectedVersion) return null;
            Reconciliation e=tx.reconciliation();
            if (e==null || !e.complete(expectedVersion)) return null;
            tx.transition(c.guard(),QrGuardPolicy.reconciled(c.guard(),c.now()),Audit.ADMIN_RECONCILED);
            return Boolean.TRUE;
        });
        return Boolean.TRUE.equals(ok);
    }
}
