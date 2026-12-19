package jp.jobridge.attendance.dto;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import jp.jobridge.attendance.dto.AttendanceManagementResult.Status;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.service.AttendanceAggregationService.AggregateMetrics;
import jp.jobridge.attendance.service.DailyTargetResolver.*;

/** Display-only projection; never recompute or round totals from rows. No raw model or notes. */
public record ReportPageView(String from, String to, String month, String referenceDate, String asOf,
        String userId, String userName, List<String> headings, List<String> totals,
        List<Summary> summaries, List<Daily> dailyRows, List<Review> reviews, List<Count> dayCounts) {
    private static final ZoneId JST=ZoneId.of("Asia/Tokyo");
    private static final DateTimeFormatter TIME=DateTimeFormatter.ofPattern("HH:mm").withZone(JST);
    private static final DateTimeFormatter STAMP=DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss").withZone(JST);
    private static final List<String> HEADINGS=List.of("通所日数","在宅日数","欠席日数","利用日数",
        "遅刻回数","早退回数","遅刻合計（分）","早退合計（分）","通所確定時間（分）","在宅確定時間（分）",
        "全確定時間（分）","利用時間未確定件数","遅刻判定不能件数","早退判定不能件数");
    public record Summary(String userId,String userName,List<String> values) {
        public Summary { values=List.copyOf(values); }
        @Override public String toString(){return "ReportSummary[REDACTED]";}
    }
    public record Daily(String date,String target,String state,String type,String plan,String actual,
            String late,String early,String usage,String review) {
        @Override public String toString(){return "ReportDaily[REDACTED]";}
    }
    public record Review(String userId,String date,String reason) {
        @Override public String toString(){return "ReportReview[REDACTED]";}
    }
    public record Count(String label,String value) {}
    public ReportPageView {
        headings=List.copyOf(headings); totals=List.copyOf(totals); summaries=List.copyOf(summaries);
        dailyRows=List.copyOf(dailyRows); reviews=List.copyOf(reviews); dayCounts=List.copyOf(dayCounts);
    }
    public static ReportPageView from(ReportSnapshot s) {
        if(s==null||s.status()!=Status.READY)throw new IllegalArgumentException("REPORT_NOT_READY");
        var q=s.criteria(); var c=s.dayCounts();
        var counts=c==null?List.<Count>of():List.of(count("対象者",c.target()),count("通所",c.onsite()),
            count("在宅",c.remote()),count("欠席",c.absent()),count("未確認",c.unconfirmed()),
            count("履歴確認",c.historyReview()),count("在籍・実績不整合",c.inconsistent()));
        return new ReportPageView(q.from().toString(),q.to().toString(),YearMonth.from(q.from()).toString(),
            s.referenceDate().toString(),STAMP.format(s.obtainedAt()),q.userId()==null?null:q.userId().toString(),
            q.userId()==null?null:s.dailyRows().getFirst().userName(),HEADINGS,values(s.aggregate().facility()),
            s.users().stream().map(u->new Summary(Long.toString(u.userId()),u.userName(),values(u.metrics()))).toList(),
            s.dailyRows().stream().map(ReportPageView::daily).toList(),
            s.aggregate().reviews().stream().map(r->new Review(Long.toString(r.userId()),r.date().toString(),reasons(r.reasons()))).toList(),
            counts);
    }
    private static List<String> values(AggregateMetrics m) {
        return List.of(n(m.onsiteDays()),n(m.remoteDays()),n(m.absentDays()),n(m.usageDays()),n(m.lateCount()),
            n(m.earlyCount()),n(m.lateMinutes()),n(m.earlyMinutes()),n(m.onsiteMinutes()),n(m.remoteMinutes()),
            n(m.totalMinutes()),n(m.usageUnconfirmed()),n(m.lateUndeterminable()),n(m.earlyUndeterminable()));
    }
    private static Daily daily(DailyReportRow r) {
        var v=r.view(); boolean saved=r.hasAttendance();
        var plan=r.referenceSchedule();
        String schedule=saved?time(v.plannedStart())+" ～ "+time(v.plannedEnd())+"（保存済み："+v.savedSource()+"）"
            :plan==null?"—":time(plan.startTime())+" ～ "+time(plan.endTime())+"（参考予定："+plan.source()+"）";
        String target=switch(r.decision()){
            case TARGET -> "集計対象"; case OUTSIDE_TARGET -> "対象外"; case REVIEW_REQUIRED -> "履歴確認"; case FUTURE_DATE -> "未来日";
        };
        String state=v==null?target:v.state()==null?"履歴確認":switch(v.state()){
            case UNCONFIRMED->"未確認";case ONSITE_IN_PROGRESS->"通所中";case ONSITE_FINISHED->"退所済み";
            case REMOTE_IN_PROGRESS->"在宅利用中";case REMOTE_FINISHED->"在宅利用終了";case END_MISSING->"終了未登録";
            case ABSENT->"欠席";case DELETED->throw new IllegalArgumentException("DELETED_REPORT_ROW");
        };
        String type=!saved?"—":switch(v.type()){case ONSITE->"通所";case REMOTE->"在宅";case ABSENT->"欠席";};
        var m=saved?v.metrics():null;
        String review=(saved&&!r.reasons().isEmpty()?"要確認：":"")+reasons(r.reasons());
        if(r.basis()==Basis.HISTORY_UNKNOWN && review.isEmpty())review="履歴不明";
        return new Daily(r.date().toString(),target,state,type,schedule,saved?actual(v.actualStart())+" ～ "+actual(v.actualEnd()):"—",
            metric(m==null?null:m.lateMinutes(),false),metric(m==null?null:m.earlyMinutes(),false),
            metric(m==null?null:m.usageSeconds(),true),review.isEmpty()?"—":review);
    }
    private static String reasons(Set<Reason> rs){
        return String.join("／",rs.stream().sorted().map(r->switch(r){
            case HISTORY_UNKNOWN->"履歴不明";case NON_ACTIVE->"非在籍（休止・終了等）";case OUTSIDE_ENROLLMENT->"在籍期間外";
        }).toList());
    }
    private static String time(LocalTime t){return t==null?"未設定":t.toString();}
    private static String actual(Long t){return t==null?"未登録":TIME.format(Instant.ofEpochSecond(t));}
    private static String metric(AttendanceMetrics.Metric m,boolean seconds){if(m==null)return "—";return switch(m.status()){
        case DETERMINED->n(seconds?m.value()/60:m.value())+"分";
        case UNDETERMINABLE->m.missingActual()?"判定不能（予定なし・実績未確定）":"判定不能（予定なし）";
        case UNCONFIRMED->"未確定";case NOT_APPLICABLE->"対象外";};
    }
    private static Count count(String label,long value){return new Count(label,n(value));}
    private static String n(long value){return Long.toString(value);}
    @Override public String toString(){return "ReportPageView[REDACTED]";}
}
