package jp.jobridge.attendance.service;

import java.util.List;
import jp.jobridge.attendance.dto.QrPunchResult;
import jp.jobridge.attendance.dto.QrPunchResult.*;
import jp.jobridge.attendance.repository.QrPunchRepository.*;
import jp.jobridge.attendance.repository.QrCredentialRepository;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static jp.jobridge.attendance.service.QrCredentialServiceTests.*;
import static jp.jobridge.attendance.service.QrPunchServiceTests.*;

class QrPunchResultTests {
    static final QrPunchResult SUCCESS=new QrPunchResult(Code.SUCCESS,Type.CHECK_IN,1L,99L,NOW/1000,USER.name());
    static final QrPunchResult REJECT=QrPunchResult.reject(Code.COOLDOWN,1L);
    static final String ID=new QrRequestIdService().issue(TERM,2,NOW,new QrRequestIdService.KeyMaterial(1,new byte[32],true));
    static final String FP=new QrRequestFingerprint().compute(TERM,ID,NEW);
    static final Fence FENCE=new Fence(TERM,2,3,ID,FP);
    final QrPunchService svc=new QrPunchService();
    @Test void resultSuccessRequiresAllFields(){assertThrows(IllegalArgumentException.class,()->new QrPunchResult(Code.SUCCESS,null,1L,99L,NOW/1000,USER.name()));assertThrows(IllegalArgumentException.class,()->new QrPunchResult(Code.SUCCESS,Type.CHECK_IN,1L,null,NOW/1000,USER.name()));assertThrows(IllegalArgumentException.class,()->new QrPunchResult(Code.SUCCESS,Type.CHECK_IN,1L,99L,NOW/1000,null));}
    @Test void rejectionNoActualOrName(){assertEquals(null,REJECT.actualAtEpochS());assertEquals(null,REJECT.type());assertEquals(null,REJECT.displayName());assertThrows(IllegalArgumentException.class,()->new QrPunchResult(Code.COOLDOWN,Type.CHECK_IN,1L,null,NOW/1000,null));}
    @Test void unknownHasNoFinalResult(){assertEquals(null,new WriteResult(Outcome.UNKNOWN,null).finalResult());assertThrows(IllegalArgumentException.class,()->new WriteResult(Outcome.UNKNOWN,SUCCESS));}
    @Test void committedRequiresFinalResult(){assertEquals(SUCCESS,new WriteResult(Outcome.COMMITTED,SUCCESS).finalResult());assertEquals(REJECT,new WriteResult(Outcome.COMMITTED,REJECT).finalResult());assertThrows(IllegalArgumentException.class,()->new WriteResult(Outcome.COMMITTED,null));}
    @Test void rollbackAndNotStartedNoSuccess(){for(var o:List.of(Outcome.ROLLED_BACK,Outcome.NOT_STARTED)){assertEquals(null,new WriteResult(o,null).finalResult());assertThrows(IllegalArgumentException.class,()->new WriteResult(o,SUCCESS));}}
    @Test void lookupMissingNeverContainsResult(){for(var s:LookupState.values())if(s!=LookupState.FOUND){assertEquals(null,new LookupResult(s,null).finalResult());assertThrows(IllegalArgumentException.class,()->new LookupResult(s,SUCCESS));}}
    @Test void lookupFoundKeepsSavedResult(){assertEquals(REJECT,new LookupResult(LookupState.FOUND,REJECT).finalResult());assertThrows(IllegalArgumentException.class,()->new LookupResult(LookupState.FOUND,null));}
    @Test void fenceRejectsInvalidAndOverflow(){assertThrows(IllegalArgumentException.class,()->new Fence(TERM,2,Long.MAX_VALUE,ID,FP));assertThrows(IllegalArgumentException.class,()->new Fence(TERM,2,3,ID,"bad"));assertThrows(IllegalArgumentException.class,()->new Fence(TERM,0,3,ID,FP));}
    @Test void bundleBindsSuccessAndScanAndGuard(){var p=svc.plan(USER,TERM,NOW,null,List.of(),BASE);var a=p.after(99);var b=new Bundle(FENCE,p,a,p.resultCandidate(a),NOW,4);assertEquals(Long.valueOf(NOW),b.scanAfterEpochMs());assertThrows(IllegalArgumentException.class,()->new Bundle(FENCE,p,a,p.resultCandidate(a),null,4));assertThrows(IllegalArgumentException.class,()->new Bundle(FENCE,p,a,p.resultCandidate(a),NOW,5));}
    @Test void bundleRejectPreservesAttendanceAndScan(){var p=svc.plan(USER,TERM,NOW,NOW-1,List.of(),BASE);var b=new Bundle(FENCE,p,null,p.resultCandidate(null),null,4);assertEquals(null,b.saved());assertEquals(null,b.scanAfterEpochMs());assertThrows(IllegalArgumentException.class,()->new Bundle(FENCE,p,null,p.resultCandidate(null),NOW,4));}
    @Test void bundleWrongTerminalOrResultRejects(){var p=svc.plan(USER,TERM,NOW,null,List.of(),BASE);var a=p.after(99);assertThrows(IllegalArgumentException.class,()->new Bundle(new Fence(8,2,3,ID,FP),p,a,SUCCESS,NOW,4));assertThrows(IllegalArgumentException.class,()->new Bundle(FENCE,p,a,REJECT,NOW,4));}
    @Test void secretsAndNameRedacted(){assertFalse(FENCE.toString().contains(ID));assertFalse(FENCE.toString().contains(FP));assertFalse(SUCCESS.toString().contains(USER.name()));assertFalse(ACTIVE.toString().contains(ACTIVE.tokenHash()));}
    @Test void credentialOutcomeUnknownCannotClaimCommit(){var O=QrCredentialRepository.Outcome.UNKNOWN;assertEquals(null,new QrCredentialRepository.WriteResult(O,null).credentialId());assertThrows(IllegalArgumentException.class,()->new QrCredentialRepository.WriteResult(O,9L));assertThrows(IllegalArgumentException.class,()->new QrCredentialRepository.WriteResult(QrCredentialRepository.Outcome.COMMITTED,null));}
    @Test void malformedCredentialHashRejected(){assertThrows(IllegalArgumentException.class,()->new QrCredentialRepository.Active(1,1,"BAD",NOW));}
}
