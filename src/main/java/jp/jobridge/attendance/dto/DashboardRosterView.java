package jp.jobridge.attendance.dto;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import jp.jobridge.attendance.model.*;

/** Server-rendered roster for the dashboard. Names, states and times only; no ids, notes or history. */
public record DashboardRosterView(String title,String hint,String total,String href,boolean ok,List<Item> items,boolean more) {
    public static final int LIMIT=10;
    private static final DateTimeFormatter HM=DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.of("Asia/Tokyo"));
    public record Item(String name,String state,String time) {}
    public DashboardRosterView { items=List.copyOf(items); }
    /** Combines one or more successful pages (same day, same meaning). A failed page makes the whole roster unavailable. */
    public static DashboardRosterView of(String title,String hint,String href,List<AttendanceSearchPage> pages){
        if(pages.stream().anyMatch(p->p.status()!=AttendanceManagementResult.Status.READY))
            return new DashboardRosterView(title,hint,"―",href,false,List.of(),false);
        long total=pages.stream().mapToLong(AttendanceSearchPage::total).sum();
        var rows=new ArrayList<AttendanceSearchRow>();pages.forEach(p->rows.addAll(p.rows()));
        rows.sort(Comparator.comparing((AttendanceSearchRow r)->r.actualStart()==null?Long.MAX_VALUE:r.actualStart()).thenComparingLong(AttendanceSearchRow::userId));
        var items=rows.stream().limit(LIMIT).map(DashboardRosterView::item).toList();
        return new DashboardRosterView(title,hint,Long.toString(total),href,true,items,total>items.size());
    }
    private static Item item(AttendanceSearchRow r){
        String time=r.actualStart()==null?"―":HM.format(Instant.ofEpochSecond(r.actualStart()))+" ～ "+(r.actualEnd()==null?"":HM.format(Instant.ofEpochSecond(r.actualEnd())));
        return new Item(r.userName(),state(r),time);
    }
    private static String state(AttendanceSearchRow r){
        if(r.state()==null)return "履歴確認";
        return switch(r.state()){case UNCONFIRMED->"未確認";case ONSITE_IN_PROGRESS->"通所中";case ONSITE_FINISHED->"退所済み";case REMOTE_IN_PROGRESS->"在宅利用中";
            case REMOTE_FINISHED->"在宅利用終了";case END_MISSING->"終了未登録";case ABSENT->"欠席";case DELETED->throw new IllegalArgumentException();};
    }
}
