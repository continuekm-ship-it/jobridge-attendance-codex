package jp.jobridge.attendance.service;

import java.time.*;
import jp.jobridge.attendance.model.AttendanceType;
import jp.jobridge.attendance.model.RegistrationMethod;
import static jp.jobridge.attendance.model.AttendanceType.*;
import static jp.jobridge.attendance.model.RegistrationMethod.*;

/** DB非依存。呼出元が確定した操作時刻・確認情報を渡す。認可・保存は行わない。 */
public final class AttendanceInputPolicy {
    public enum Result { VALID, WARNING_SAME_TIME }
    public enum EditMode { KEEP, REMOVE, MINUTE, SECOND }
    public record Actual(Long epochSecond, RegistrationMethod method) {
        public Actual {
            if ((epochSecond == null) != (method == null)) throw new IllegalArgumentException("INVALID_ACTUAL_METHOD");
        }
    }
    public record ActualPair(Actual start, Actual end) {
        public ActualPair {
            if (start == null || end == null) throw new IllegalArgumentException("REQUIRED_ACTUAL_PAIR");
        }
    }
    public record TimeEdit(EditMode mode, String value) {
        public TimeEdit {
            if (mode == null || ((mode == EditMode.KEEP || mode == EditMode.REMOVE) != (value == null)))
                throw new IllegalArgumentException("INVALID_EDIT_MODE");
        }
    }
    private final ScheduleInputPolicy schedules = new ScheduleInputPolicy();
    private static final Actual EMPTY = new Actual(null,null);

    public Result validate(LocalDate date, AttendanceType type, ActualPair actual,
                           String contact, String note, String reason, long operationEpochSecond,
                           boolean sameTimeConfirmed) {
        AttendanceCalculator.requireDate(date);
        LocalDate operationDate;
        try { operationDate = Instant.ofEpochSecond(operationEpochSecond).atZone(AttendanceCalculator.JST).toLocalDate(); }
        catch (DateTimeException ex) { throw new IllegalArgumentException("INVALID_OPERATION_TIME"); }
        AttendanceCalculator.requireDate(operationDate);
        if (date.isAfter(operationDate)) throw new IllegalArgumentException("FUTURE_DATE");
        validateShape(type,date,actual);
        validateContact(type,contact); validateText(note); validateText(reason);
        Long s=actual.start().epochSecond(), e=actual.end().epochSecond();
        if ((s!=null && s>operationEpochSecond)||(e!=null && e>operationEpochSecond))
            throw new IllegalArgumentException("FUTURE_ACTUAL");
        return s!=null && s.equals(e) && !sameTimeConfirmed ? Result.WARNING_SAME_TIME : Result.VALID;
    }
    private static void validateShape(AttendanceType type, LocalDate date, ActualPair pair) {
        if (pair == null) throw new IllegalArgumentException("REQUIRED_ACTUAL_PAIR");
        AttendanceCalculator.validateActualShape(type,date,pair.start().epochSecond(),pair.end().epochSecond());
        if (type==REMOTE && (pair.start().method()!=MANUAL || (pair.end().method()!=null && pair.end().method()!=MANUAL)))
            throw new IllegalArgumentException("REMOTE_REQUIRES_MANUAL");
    }
    public Actual manualActual(LocalDate date, String value, boolean detailed) {
        AttendanceCalculator.requireDate(date);
        if (value == null || value.isEmpty()) return EMPTY;
        return new Actual(parseEpoch(date,value,detailed),MANUAL);
    }
    private long parseEpoch(LocalDate date, String value, boolean detailed) {
        AttendanceCalculator.requireDate(date);
        LocalTime time;
        if (detailed) {
            if (value == null || !value.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9]"))
                throw new IllegalArgumentException("INVALID_SECOND_FORMAT");
            time=LocalTime.parse(value);
        } else {
            time=schedules.parseTime(value);
            if (time==null) throw new IllegalArgumentException("REQUIRED_TIME");
        }
        return date.atTime(time).atZone(AttendanceCalculator.JST).toEpochSecond();
    }
    private Actual edit(LocalDate date, Actual old, TimeEdit edit) {
        if (edit==null) throw new IllegalArgumentException("REQUIRED_EDIT");
        return switch(edit.mode()) {
            case KEEP -> old;
            case REMOVE -> EMPTY;
            case MINUTE, SECOND -> {
                boolean detailed=edit.mode()==EditMode.SECOND;
                long candidate=parseEpoch(date,edit.value(),detailed);
                Long previous=old.epochSecond();
                // 通常分表示の未変更は元の秒・方法を保つ。詳細秒指定も値が同一なら維持。
                if (previous!=null && (detailed ? previous==candidate : AttendanceCalculator.timeOnDate(date,previous).withSecond(0).equals(AttendanceCalculator.timeOnDate(date,candidate)))) yield old;
                yield new Actual(candidate,MANUAL);
            }
        };
    }
    /** 形態・時刻だけの訂正候補。保存前にvalidateで操作時刻・確認・連絡等を再検証する。 */
    public ActualPair deriveCorrection(LocalDate date, AttendanceType oldType, ActualPair before,
                                      AttendanceType newType, TimeEdit start, TimeEdit end) {
        validateShape(oldType,date,before);
        if (newType==null || start==null || end==null) throw new IllegalArgumentException("REQUIRED_CORRECTION");
        if (newType==ABSENT) {
            if (start.mode()==EditMode.MINUTE || start.mode()==EditMode.SECOND || end.mode()==EditMode.MINUTE || end.mode()==EditMode.SECOND)
                throw new IllegalArgumentException("ABSENT_ACTUAL");
            return new ActualPair(EMPTY,EMPTY);
        }
        Actual s=edit(date,before.start(),start), e=edit(date,before.end(),end);
        if (oldType==ONSITE && newType==REMOTE) {
            if(s.epochSecond()!=null) s=new Actual(s.epochSecond(),MANUAL);
            if(e.epochSecond()!=null) e=new Actual(e.epochSecond(),MANUAL);
        }
        ActualPair result=new ActualPair(s,e); validateShape(newType,date,result); return result;
    }
    public void validateContact(AttendanceType type, String contact) {
        if (type==null || (contact!=null && (type!=ABSENT || (!contact.equals("CONTACTED") && !contact.equals("NOT_CONTACTED")))))
            throw new IllegalArgumentException("INVALID_CONTACT_STATUS");
    }
    public void validateText(String value) {
        if(value==null) return;
        for(int i=0;i<value.length();) {
            char ch=value.charAt(i);
            if(Character.isHighSurrogate(ch)) {
                if(i+1>=value.length() || !Character.isLowSurrogate(value.charAt(i+1))) throw new IllegalArgumentException("INVALID_UNICODE");
            } else if(Character.isLowSurrogate(ch)) throw new IllegalArgumentException("INVALID_UNICODE");
            i+=Character.charCount(value.codePointAt(i));
        }
        if(value.codePointCount(0,value.length())>500) throw new IllegalArgumentException("TEXT_TOO_LONG");
    }
}
