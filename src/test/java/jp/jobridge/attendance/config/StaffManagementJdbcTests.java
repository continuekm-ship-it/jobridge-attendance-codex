package jp.jobridge.attendance.config;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import jp.jobridge.attendance.dto.StaffManagementResult.Status;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.repository.StaffManagementRepository.Action;
import jp.jobridge.attendance.repository.StaffManagementRepository.Command;
import jp.jobridge.attendance.security.StaffPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** Mock JDBC/TX outcome contracts only. Does not prove MariaDB locking or commit behavior. */
class StaffManagementJdbcTests {
    private static final Instant NOW=Instant.parse("2026-12-14T00:00:00Z");
    private static final long MS=NOW.toEpochMilli();
    private static final String HASH="$argon2id$v=19$m=19456,t=2,p=1$AAAAAAAAAAAAAAAAAAAAAA$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    private static final String NEW_HASH="$argon2id$v=19$m=19456,t=2,p=1$AQAAAAAAAAAAAAAAAAAAAA$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    private static final StaffPrincipal ADMIN=new StaffPrincipal(1,StaffRole.ADMIN,1,false);
    private record Row(long id,String login,String name,StaffRole role,boolean active,boolean forced,long auth,long version,long updated) {}
    private static Row actor() { return new Row(1,"admin","Administrator",StaffRole.ADMIN,true,false,1,2,0); }
    private static Row target(boolean active,StaffRole role) { return new Row(2,"target","Target",role,active,false,3,4,0); }
    private static Row created(long id,String login,String name,StaffRole role) { return new Row(id,login,name,role,true,true,1,1,MS); }
    private final ValidatingDataSource source=mock(ValidatingDataSource.class);
    private final Connection connection=mock(Connection.class);
    private StaffJdbcRepository repo;
    @BeforeEach void setup() throws Exception {
        repo=new StaffJdbcRepository(source,Clock.fixed(NOW,ZoneOffset.UTC));
        when(source.inTransaction(eq(5),org.mockito.ArgumentMatchers.<Function<Connection,Object>>any())).thenAnswer(call->{
            Function<Connection,Object> work=call.getArgument(1);
            try{return work.apply(connection);}catch(RuntimeException e){e.addSuppressed(new ValidatingDataSource.TransactionFailure(ValidatingDataSource.Outcome.ROLLED_BACK,Set.of()));throw e;}
        });
    }
    private PreparedStatement rows(Row... rows) throws SQLException {
        var ps=mock(PreparedStatement.class); var rs=mock(ResultSet.class); var index=new AtomicInteger(-1); boolean[] nil={false};
        when(ps.executeQuery()).thenReturn(rs); when(rs.next()).thenAnswer(c->index.incrementAndGet()<rows.length);
        when(rs.getLong(anyString())).thenAnswer(c->{Row r=rows[index.get()]; String column=c.getArgument(0); nil[0]=column.equals("locked_until_epoch_ms"); return switch(column){case "id"->r.id();case "auth_version"->r.auth();case "version"->r.version();case "created_at_epoch_ms","updated_at_epoch_ms"->r.updated();default->0L;};});
        when(rs.getString(anyString())).thenAnswer(c->{Row r=rows[index.get()]; String column=c.getArgument(0); nil[0]=false; return switch(column){case "login_id"->r.login();case "name"->r.name();case "role"->r.role().name();case "password_hash"->HASH;default->null;};});
        when(rs.getInt(anyString())).thenAnswer(c->{Row r=rows[index.get()]; String column=c.getArgument(0); nil[0]=false; return switch(column){case "is_active"->r.active()?1:0;case "must_change_password"->r.forced()?1:0;default->0;};});
        when(rs.wasNull()).thenAnswer(c->{boolean result=nil[0];nil[0]=false;return result;});
        return ps;
    }
    private PreparedStatement scan(Row... rows) throws SQLException { var p=rows(rows); when(connection.prepareStatement(StaffManagementSql.LOCK_ALL)).thenReturn(p); return p; }
    private PreparedStatement write(String sql) throws SQLException {var p=mock(PreparedStatement.class);when(connection.prepareStatement(sql)).thenReturn(p);when(p.executeUpdate()).thenReturn(1);return p;}
    private Command cmd(Action action,long target,long version,String name,StaffRole role,String hash) {return new Command(action,target,version,null,name,role,hash);}
    private Status change(Command cmd) {return repo.change(ADMIN,cmd,NOW,null);}
    @Test void missingOrStaffPrincipalCannotEnterTransaction() {
        var cmd=cmd(Action.DEACTIVATE,2,4,null,null,null);
        assertEquals(Status.DENIED,repo.change(null,cmd,NOW,null));
        assertEquals(Status.DENIED,repo.change(new StaffPrincipal(2,StaffRole.STAFF,3,false),cmd,NOW,null)); verifyNoInteractions(source,connection);
    }
    @Test void malformedCommandRejectedWithoutTransaction() {
        assertEquals(Status.INVALID_INPUT,change(new Command(Action.RENAME,2,4,"new-id","A",null,null)));
        assertEquals(Status.INVALID_INPUT,change(cmd(Action.RESET_PASSWORD,2,4,null,null,"plaintext"))); verifyNoInteractions(source,connection);
    }
    @Test void staleOrDisabledAdminCannotMutate() throws Exception {
        scan(new Row(1,"admin","Administrator",StaffRole.ADMIN,false,false,1,2,0),target(true,StaffRole.ADMIN));
        assertEquals(Status.DENIED,change(cmd(Action.DEACTIVATE,2,4,null,null,null)));
        verify(connection,never()).prepareStatement(StaffManagementSql.DEACTIVATE);
    }
    @Test void actorAuthVersionRecheckedUnderLock() throws Exception {
        scan(new Row(1,"admin","Administrator",StaffRole.ADMIN,true,false,2,2,0),target(true,StaffRole.STAFF));
        assertEquals(Status.DENIED,change(cmd(Action.RENAME,2,4,"new",null,null))); verify(connection,never()).prepareStatement(StaffManagementSql.RENAME);
    }
    @Test void forcedOrDowngradedActorCannotMutate() throws Exception {
        scan(new Row(1,"admin","Administrator",StaffRole.ADMIN,true,true,1,2,0),target(true,StaffRole.ADMIN));
        assertEquals(Status.DENIED,change(cmd(Action.DEACTIVATE,2,4,null,null,null)));
        scan(new Row(1,"admin","Administrator",StaffRole.STAFF,true,false,1,2,0),target(true,StaffRole.ADMIN));
        assertEquals(Status.DENIED,change(cmd(Action.DEACTIVATE,2,4,null,null,null)));
        verify(connection,never()).prepareStatement(StaffManagementSql.DEACTIVATE);
    }
    @Test void listReauthorizesAndKeepsInactiveWithoutSecretProjection() throws Exception {
        var actorRows=rows(actor());
        when(connection.prepareStatement(StaffJdbcSql.LOCK_BY_ID)).thenReturn(actorRows);
        var ps=rows(actor(),target(false,StaffRole.STAFF)); when(connection.prepareStatement(StaffJdbcSql.SUMMARIES)).thenReturn(ps);
        var result=repo.list(ADMIN,NOW); assertEquals(Status.SUCCESS,result.status()); assertEquals(2,result.staff().size()); assertFalse(result.staff().getLast().active());
        verify(ps.executeQuery(),never()).getString("password_hash");
    }
    @Test void staleTargetVersionProducesAuditWithoutUpdate() throws Exception {
        scan(actor(),target(true,StaffRole.STAFF)); var audit=write(StaffManagementSql.FAILURE);
        assertEquals(Status.CONFLICT,change(cmd(Action.RENAME,2,3,"new",null,null)));
        verify(audit).setString(5,"CONFLICT"); verify(connection,never()).prepareStatement(StaffManagementSql.RENAME);
    }
    @Test void absentTargetProducesFixedNoTargetAudit() throws Exception {
        scan(actor()); var audit=write(StaffManagementSql.FAILURE_NO_TARGET);
        assertEquals(Status.NOT_FOUND,change(cmd(Action.DEACTIVATE,2,4,null,null,null))); verify(audit).setString(4,"NOT_FOUND");
    }
    @Test void createLocksThenInsertsThenAuditsDistinctActorAndTarget() throws Exception {
        var locked=scan(actor()); var insert=write(StaffManagementSql.INSERT);
        var createdRows=rows(created(2,"new","New",StaffRole.STAFF));
        when(connection.prepareStatement(StaffManagementSql.LOCK_LOGIN)).thenReturn(createdRows);
        var audit=write(StaffManagementSql.withAddress(StaffManagementSql.SUCCESS));
        assertEquals(Status.SUCCESS,repo.change(ADMIN,new Command(Action.CREATE,0,0,"new","New",StaffRole.STAFF,HASH),NOW,"192.0.2.8"));
        var order=inOrder(locked,insert,audit); order.verify(locked).executeQuery(); order.verify(insert).executeUpdate(); order.verify(audit).executeUpdate();
        verify(audit).setLong(2,1); verify(audit).setString(4,"2"); verify(audit).setString(5,"192.0.2.8");
    }
    @Test void duplicateLoginIncludingInactiveNeverInserts() throws Exception {
        scan(actor(),target(false,StaffRole.STAFF)); write(StaffManagementSql.FAILURE_NO_TARGET);
        assertEquals(Status.DUPLICATE_LOGIN,change(new Command(Action.CREATE,0,0,"target","New",StaffRole.STAFF,HASH))); verify(connection,never()).prepareStatement(StaffManagementSql.INSERT);
    }
    @Test void renameSelfUsesVersionWithoutAuthUpdateAndAudits() throws Exception {
        scan(actor()); var update=write(StaffManagementSql.RENAME); var audit=write(StaffManagementSql.SUCCESS);
        assertEquals(Status.SUCCESS,change(cmd(Action.RENAME,1,2,"New name",null,null)));
        verify(update).setLong(3,1); verify(update).setLong(4,2); verify(update).setLong(5,1); verify(audit).setString(4,"1");
    }
    @Test void sameNameReturnsNoChangeWithoutUpdate() throws Exception {
        scan(actor()); assertEquals(Status.NO_CHANGE,change(cmd(Action.RENAME,1,2,"Administrator",null,null))); verify(connection,never()).prepareStatement(StaffManagementSql.RENAME);
    }
    @Test void selfDemotionDeactivationAndResetRefusedEvenDirectly() throws Exception {
        scan(actor()); write(StaffManagementSql.FAILURE); assertEquals(Status.DENIED,change(cmd(Action.CHANGE_ROLE,1,2,null,StaffRole.STAFF,null)));
        scan(actor()); assertEquals(Status.DENIED,change(cmd(Action.DEACTIVATE,1,2,null,null,null)));
        scan(actor()); assertEquals(Status.DENIED,change(cmd(Action.RESET_PASSWORD,1,2,null,null,HASH)));
        verify(connection,never()).prepareStatement(StaffManagementSql.ROLE); verify(connection,never()).prepareStatement(StaffManagementSql.DEACTIVATE); verify(connection,never()).prepareStatement(StaffManagementSql.RESET_PASSWORD);
    }
    @Test void twoAdminSequentialSnapshotsModelLosingActorNotActualConcurrency() throws Exception {
        scan(actor(),target(true,StaffRole.ADMIN)); var update=write(StaffManagementSql.DEACTIVATE); write(StaffManagementSql.SUCCESS);
        assertEquals(Status.SUCCESS,change(cmd(Action.DEACTIVATE,2,4,null,null,null)));
        scan(actor(),new Row(2,"target","Target",StaffRole.ADMIN,false,false,4,5,MS));
        assertEquals(Status.DENIED,repo.change(new StaffPrincipal(2,StaffRole.ADMIN,3,false),cmd(Action.DEACTIVATE,1,2,null,null,null),NOW,null));
        verify(update,times(1)).executeUpdate();
    }
    @Test void roleUpdateBindsLockedTargetVersions() throws Exception {
        scan(actor(),target(true,StaffRole.ADMIN)); var update=write(StaffManagementSql.ROLE); write(StaffManagementSql.SUCCESS);
        assertEquals(Status.SUCCESS,change(cmd(Action.CHANGE_ROLE,2,4,null,StaffRole.STAFF,null)));
        verify(update).setString(1,"STAFF"); verify(update).setLong(3,2); verify(update).setLong(4,4); verify(update).setLong(5,3);
    }
    @Test void resetInactiveUsesNoActivationAndReactivationRequiresNewHash() throws Exception {
        scan(actor(),target(false,StaffRole.STAFF)); var reset=write(StaffManagementSql.RESET_PASSWORD); write(StaffManagementSql.SUCCESS);
        assertEquals(Status.SUCCESS,change(cmd(Action.RESET_PASSWORD,2,4,null,null,HASH))); verify(reset).setString(1,HASH);
        scan(actor(),target(false,StaffRole.STAFF)); write(StaffManagementSql.FAILURE);
        assertEquals(Status.DENIED,change(cmd(Action.REACTIVATE,2,4,null,null,HASH)));
        verify(connection,never()).prepareStatement(StaffManagementSql.REACTIVATE);
        scan(actor(),target(false,StaffRole.STAFF)); var reactivation=write(StaffManagementSql.REACTIVATE);
        assertEquals(Status.SUCCESS,change(cmd(Action.REACTIVATE,2,4,null,null,NEW_HASH))); verify(reactivation).setLong(4,4);
    }
    @Test void reactivationPreflightLocksAscendingAndReturnsRedactedOldHash() throws Exception {
        var first=rows(actor()); var second=rows(target(false,StaffRole.STAFF)); when(connection.prepareStatement(StaffJdbcSql.LOCK_BY_ID)).thenReturn(first,second);
        var preparation=repo.prepareReactivation(ADMIN,2,4,NOW);
        assertEquals(Status.SUCCESS,preparation.status()); assertEquals(HASH,preparation.previousHash()); assertFalse(preparation.toString().contains(HASH));
        var order=inOrder(first,second); order.verify(first).setLong(1,1); order.verify(second).setLong(1,2);
        verify(connection,never()).prepareStatement(StaffManagementSql.REACTIVATE);
    }
    @Test void auditFailureReportsConfirmedRollbackOnlyOnce() throws Exception {
        scan(actor(),target(true,StaffRole.STAFF)); var update=write(StaffManagementSql.RENAME); var audit=write(StaffManagementSql.SUCCESS); when(audit.executeUpdate()).thenThrow(new SQLException("synthetic"));
        assertEquals(Status.ROLLED_BACK,change(cmd(Action.RENAME,2,4,"new",null,null))); verify(update,times(1)).executeUpdate(); verify(source,times(1)).inTransaction(eq(5),any());
    }
    @Test void unknownCommitNeverRetries() throws Exception {
        when(source.inTransaction(eq(5),org.mockito.ArgumentMatchers.<Function<Connection,Object>>any())).thenThrow(new IllegalStateException("unconfirmed"));
        assertEquals(Status.COMMIT_UNKNOWN,change(cmd(Action.RENAME,2,4,"new",null,null))); verify(source,times(1)).inTransaction(eq(5),any());
    }
    @Test void initialAdminPrimitiveOnlyEmptyTableAndSystemAudit() throws Exception {
        scan(); var insert=write(StaffManagementSql.INSERT);
        var createdRows=rows(created(1,"first","First",StaffRole.ADMIN));
        when(connection.prepareStatement(StaffManagementSql.LOCK_LOGIN)).thenReturn(createdRows);
        var audit=write(StaffManagementSql.BOOTSTRAP_AUDIT);
        assertEquals(Status.SUCCESS,repo.initializeFirstAdministrator("first","First",HASH,NOW)); verify(insert).setString(4,"ADMIN"); verify(audit).setString(2,"1");
        scan(actor()); assertEquals(Status.DENIED,repo.initializeFirstAdministrator("first","First",HASH,NOW)); verify(insert,times(1)).executeUpdate();
    }
}
