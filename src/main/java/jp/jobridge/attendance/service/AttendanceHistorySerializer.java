package jp.jobridge.attendance.service;

import java.util.*;
import jp.jobridge.attendance.model.Attendance;
import jp.jobridge.attendance.service.AttendanceChangePolicy.Operation;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.core.StreamReadFeature;

/** Existing Jackson 3; no new dependency. Explicit stable business keys and nulls. */
public final class AttendanceHistorySerializer {
    private final JsonMapper mapper=JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    public record Change(Operation operation,long attendanceId,String beforeJson,String afterJson,long staffId,String reason,long operatedAtEpochMs){
        @Override public String toString(){return "AttendanceHistoryChange[REDACTED]";}
    }
    private static Object str(Object x){return x==null?null:x.toString();}
    private static Map<String,Object> fields(Attendance a){
        Objects.requireNonNull(a);var m=new LinkedHashMap<String,Object>();
        m.put("schemaVersion",1);m.put("id",a.id());m.put("userId",a.userId());m.put("attendanceDate",str(a.attendanceDate()));m.put("attendanceType",str(a.attendanceType()));
        m.put("scheduledStartTime",str(a.scheduledStartTime()));m.put("scheduledEndTime",str(a.scheduledEndTime()));m.put("scheduleSource",str(a.scheduleSource()));
        m.put("actualStartAtEpochS",a.actualStartAtEpochS());m.put("actualEndAtEpochS",a.actualEndAtEpochS());m.put("contactStatus",a.contactStatus());
        m.put("startMethod",str(a.startMethod()));m.put("endMethod",str(a.endMethod()));m.put("note",a.note());m.put("createdByStaffId",a.createdByStaffId());m.put("updatedByStaffId",a.updatedByStaffId());m.put("terminalId",a.terminalId());
        m.put("isDeleted",a.isDeleted());m.put("deletedAtEpochMs",a.deletedAtEpochMs());m.put("deletedByStaffId",a.deletedByStaffId());m.put("version",a.version());m.put("createdAtEpochMs",a.createdAtEpochMs());m.put("updatedAtEpochMs",a.updatedAtEpochMs());return m;
    }
    public String json(Attendance a){String s=mapper.writeValueAsString(fields(a));if(!matches(s,a))throw new IllegalStateException("INVALID_HISTORY_JSON");return s;}
    public boolean matches(String json,Attendance a){
        if(json==null||a==null)return false;
        try{Map<?,?> got=mapper.readValue(json,Map.class);var expected=fields(a);if(got==null||!got.keySet().equals(expected.keySet()))return false;
            for(var e:expected.entrySet()){Object x=e.getValue(),y=got.get(e.getKey());if(x instanceof Number){if(!(y instanceof Integer||y instanceof Long||y instanceof java.math.BigInteger)||!x.toString().equals(y.toString()))return false;}
                else if(!Objects.equals(x,y))return false;}return true;
        }catch(RuntimeException e){return false;}
    }
    /** Strict typed read of the version-1 snapshot; no silent defaults or coercions. */
    public Attendance read(String json){
        try {
            Map<?,?> m=mapper.readValue(json,Map.class);
            if(m==null||number(m,"schemaVersion")!=1L)throw new IllegalArgumentException("INVALID_HISTORY_VERSION");
            Object flag=m.get("isDeleted");if(!(flag instanceof Boolean deleted))throw new IllegalArgumentException("INVALID_HISTORY_FLAG");
            Attendance a=new Attendance(number(m,"id"),number(m,"userId"),java.time.LocalDate.parse(string(m,"attendanceDate")),
                jp.jobridge.attendance.model.AttendanceType.valueOf(string(m,"attendanceType")),time(m,"scheduledStartTime"),time(m,"scheduledEndTime"),Attendance.Source.valueOf(string(m,"scheduleSource")),
                nullableNumber(m,"actualStartAtEpochS"),nullableNumber(m,"actualEndAtEpochS"),string(m,"contactStatus"),method(m,"startMethod"),method(m,"endMethod"),string(m,"note"),
                nullableNumber(m,"createdByStaffId"),nullableNumber(m,"updatedByStaffId"),nullableNumber(m,"terminalId"),deleted,nullableNumber(m,"deletedAtEpochMs"),nullableNumber(m,"deletedByStaffId"),number(m,"version"),number(m,"createdAtEpochMs"),number(m,"updatedAtEpochMs"));
            if(!matches(json,a))throw new IllegalArgumentException("INVALID_HISTORY_FIELDS");return a;
        } catch(RuntimeException e){throw new IllegalArgumentException("INVALID_HISTORY_JSON");}
    }
    private static Long nullableNumber(Map<?,?> m,String key){Object v=m.get(key);if(v==null)return null;
        if(v instanceof Integer i)return i.longValue();if(v instanceof Long l)return l;if(v instanceof java.math.BigInteger b)return b.longValueExact();throw new IllegalArgumentException("INVALID_HISTORY_NUMBER");}
    private static long number(Map<?,?> m,String key){return Objects.requireNonNull(nullableNumber(m,key));}
    private static String string(Map<?,?> m,String key){Object v=m.get(key);if(v==null||v instanceof String)return (String)v;throw new IllegalArgumentException("INVALID_HISTORY_STRING");}
    private static java.time.LocalTime time(Map<?,?> m,String key){String v=string(m,key);return v==null?null:java.time.LocalTime.parse(v);}
    private static jp.jobridge.attendance.model.RegistrationMethod method(Map<?,?> m,String key){String v=string(m,key);return v==null?null:jp.jobridge.attendance.model.RegistrationMethod.valueOf(v);}
    public Change change(Operation op,Attendance before,Attendance after,long actor,String reason,long ms){
        Objects.requireNonNull(op);Objects.requireNonNull(after);new AttendanceInputPolicy().validateText(reason);
        if(actor<=0||after.updatedByStaffId()==null||after.updatedByStaffId()!=actor||after.updatedAtEpochMs()!=ms||((op==Operation.CREATE)!=(before==null))
            ||(before!=null&&(before.id()!=after.id()||before.userId()!=after.userId()||!before.attendanceDate().equals(after.attendanceDate())||after.version()!=Math.addExact(before.version(),1)||!Objects.equals(before.createdByStaffId(),after.createdByStaffId())||!Objects.equals(before.terminalId(),after.terminalId())||before.createdAtEpochMs()!=after.createdAtEpochMs()||after.updatedAtEpochMs()<before.updatedAtEpochMs())))throw new IllegalArgumentException("INVALID_HISTORY_CHANGE");
        if(op==Operation.CREATE&&(after.version()!=1||after.isDeleted()||after.createdByStaffId()==null||after.createdByStaffId()!=actor||after.terminalId()!=null||after.createdAtEpochMs()!=ms||after.startMethod()==jp.jobridge.attendance.model.RegistrationMethod.QR||after.endMethod()==jp.jobridge.attendance.model.RegistrationMethod.QR)||op==Operation.CORRECT&&(before.isDeleted()||after.isDeleted())||op==Operation.DELETE&&(before.isDeleted()||!after.isDeleted())||op==Operation.RESTORE&&(!before.isDeleted()||after.isDeleted()))throw new IllegalArgumentException("INVALID_HISTORY_OPERATION");
        if((op==Operation.DELETE||op==Operation.RESTORE)&&!sameBusiness(before,after))throw new IllegalArgumentException("INVALID_DELETE_RESTORE_CHANGE");
        if(op==Operation.DELETE&&(!Objects.equals(after.deletedByStaffId(),actor)||!Objects.equals(after.deletedAtEpochMs(),ms)))throw new IllegalArgumentException("INVALID_DELETION_ACTOR_TIME");
        return new Change(op,after.id(),before==null?null:json(before),json(after),actor,reason,ms);
    }
    private static boolean sameBusiness(Attendance a,Attendance b){
        return a.attendanceType()==b.attendanceType()&&Objects.equals(a.scheduledStartTime(),b.scheduledStartTime())&&Objects.equals(a.scheduledEndTime(),b.scheduledEndTime())&&a.scheduleSource()==b.scheduleSource()
            &&Objects.equals(a.actualStartAtEpochS(),b.actualStartAtEpochS())&&Objects.equals(a.actualEndAtEpochS(),b.actualEndAtEpochS())&&Objects.equals(a.contactStatus(),b.contactStatus())&&a.startMethod()==b.startMethod()&&a.endMethod()==b.endMethod()&&Objects.equals(a.note(),b.note());
    }
}
