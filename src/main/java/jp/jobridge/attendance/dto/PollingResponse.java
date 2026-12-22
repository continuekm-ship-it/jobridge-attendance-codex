package jp.jobridge.attendance.dto;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.service.AttendanceQueryCondition;
import jp.jobridge.attendance.service.DailyAttendanceCounter.Counts;

/** Minimal explicit browser projection. No raw model, notes, history, credentials or write tokens. */
public record PollingResponse(String date,String asOf,boolean warning,boolean canRegister,
        List<Row> rows,String total,String page,String maxPage,List<Card> cards) {
    private static final ZoneId JST=ZoneId.of("Asia/Tokyo");
    private static final DateTimeFormatter MIN=DateTimeFormatter.ofPattern("HH:mm").withZone(JST), STAMP=DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss").withZone(JST);
    public record Row(String userId,String name,String date,String type,String state,String plan,String actual,
                      String late,String early,String usage,String review,String action,String href) {
        /** Display helpers only (not part of the JSON; the polling script mirrors them). */
        public String badge(){return switch(state){case "通所中","在宅利用中"->"s-in";case "退所済み","在宅利用終了"->"s-done";case "未確認"->"s-wait";case "終了未登録","履歴確認"->"s-bad";case "欠席"->"s-abs";default->"";};}
        public String lateEarly(){
            if(late.startsWith("判定不能（予定なし")&&early.startsWith("判定不能（予定なし"))return "予定なし（判定なし）";
            return "遅刻："+late+"\n早退："+early;
        }
    }
    public record Card(String label,String value,String href) {}
    public PollingResponse { rows=List.copyOf(rows); cards=List.copyOf(cards); }
    public static PollingResponse attendance(AttendanceSearchPage p,SessionStatus s,boolean details,boolean register,String ctx){
        long max=p.total()==0?1:(p.total()-1)/20+1;
        return new PollingResponse(p.referenceDate().toString(),STAMP.format(p.asOf()),s.warning(),register,
            p.rows().stream().map(r->row(r,details,register,ctx)).toList(),Long.toString(p.total()),Long.toString(p.page()),Long.toString(max),List.of());
    }
    public static PollingResponse dashboard(DashboardSnapshot d,SessionStatus s,String ctx){
        Counts c=d.counts();String date=d.referenceDate().toString(),base=ctx+"/attendance?date="+date;
        List<Card> cards=List.of(card("在籍中",c.target(),base),card("通所",c.onsite(),base+"&type=ONSITE"),
            card("在宅",c.remote(),base+"&type=REMOTE"),card("欠席",c.absent(),base+"&type=ABSENT"),
            card("未確認",c.unconfirmed(),base+"&state=UNCONFIRMED"),card("遅刻",c.late(),base+"&late=YES"),
            card("早退",c.early(),base+"&early=YES"),card("遅刻判定不能",c.lateUndeterminable(),base+"&late=UNDETERMINABLE"),
            card("早退判定不能",c.earlyUndeterminable(),base+"&early=UNDETERMINABLE"),card("早退未確定",c.earlyUnconfirmed(),base+"&early=UNCONFIRMED"),
            card("過去日終了未登録（全期間）",d.pastIncompleteCount(),ctx+"/attendance?mode=INCOMPLETE"));
        return new PollingResponse(date,STAMP.format(d.asOf()),s.warning(),false,List.of(),null,null,null,cards);
    }
    private static Card card(String label,long n,String href){return new Card(label,Long.toString(n),href);}
    private static Row row(AttendanceSearchRow r,boolean details,boolean register,String ctx){
        var ref=r.referenceSchedule(); var m=r.metrics();
        String plan=r.attendanceId()!=null?time(r.plannedStart())+" ～ "+time(r.plannedEnd())+"（保存済み）":ref==null?"—":time(ref.startTime())+" ～ "+time(ref.endTime())+"（参考予定）";
        String href=r.attendanceId()!=null&&details?ctx+"/attendance/"+r.attendanceId():r.attendanceId()==null&&register?ctx+"/attendance/new?date="+r.date()+"&userId="+r.userId():null;
        String reason=r.reasons().stream().sorted().map(x->switch(x){case HISTORY_UNKNOWN->"履歴不明";case NON_ACTIVE->"非在籍";case OUTSIDE_ENROLLMENT->"期間外";}).reduce((a,b)->a+"／"+b).orElse("");
        return new Row(Long.toString(r.userId()),r.userName(),r.date().toString(),r.type()==null?"—":switch(r.type()){case ONSITE->"通所";case REMOTE->"在宅";case ABSENT->"欠席";},
            r.state()==null?"履歴確認":switch(r.state()){case UNCONFIRMED->"未確認";case ONSITE_IN_PROGRESS->"通所中";case ONSITE_FINISHED->"退所済み";case REMOTE_IN_PROGRESS->"在宅利用中";case REMOTE_FINISHED->"在宅利用終了";case END_MISSING->"終了未登録";case ABSENT->"欠席";case DELETED->throw new IllegalArgumentException();},
            plan,actual(r.actualStart())+" ～ "+actual(r.actualEnd()),metric(m==null?null:m.lateMinutes(),false),metric(m==null?null:m.earlyMinutes(),false),metric(m==null?null:m.usageSeconds(),true),
            (r.inconsistent()?"要確認：":"")+reason,href==null?"":r.attendanceId()==null?"登録":"詳細",href);
    }
    private static String time(LocalTime t){return t==null?"未設定":t.toString();}
    private static String actual(Long n){return n==null?"未登録":MIN.format(Instant.ofEpochSecond(n));}
    private static String metric(AttendanceMetrics.Metric m,boolean seconds){if(m==null)return "—";return switch(m.status()){
        case DETERMINED->(seconds?m.value()/60:m.value())+"分";case UNDETERMINABLE->m.missingActual()?"判定不能（予定なし・実績未確定）":"判定不能（予定なし）";case UNCONFIRMED->"未確定";case NOT_APPLICABLE->"対象外";};}
    public static String url(String ctx,AttendanceQueryCondition q,long page){
        var b=new StringBuilder(ctx).append("/attendance?");
        if(q.criteria()==null)b.append("mode=INCOMPLETE");else{var c=q.criteria();b.append("startDate=").append(c.startDate()).append("&endDate=").append(c.endDate());param(b,"name",c.name());param(b,"kana",c.kana());param(b,"type",q.type());param(b,"state",q.state());param(b,"late",q.late());param(b,"early",q.early());}
        param(b,"userId",q.userId());param(b,"page",page);return b.toString();
    }
    private static void param(StringBuilder b,String key,Object val){if(val!=null)b.append('&').append(key).append('=').append(URLEncoder.encode(val.toString(),StandardCharsets.UTF_8));}
}
