package jp.jobridge.attendance.dto;

/** 確定保存結果の値。署名・原文・秘密は保持しない。
 * UNKNOWN/rollback等のTX結果とは別型。実際の返却はcommit確認・照会認可の後のみ。 */
public record QrPunchResult(Code code,Type type,Long userId,Long attendanceId,Long actualAtEpochS,String displayName) {
    public enum Type { CHECK_IN, CHECK_OUT }
    public enum Code { SUCCESS, INVALID_QR, INELIGIBLE, COOLDOWN, ALREADY_FINISHED, REMOTE_OR_ABSENT, DELETED_ONLY, INVALID_ACTUAL_TIME }
    public QrPunchResult {
        if(code==null||userId!=null&&userId<=0||attendanceId!=null&&attendanceId<=0)
            throw new IllegalArgumentException("INVALID_QR_RESULT");
        if(code==Code.SUCCESS) {
            if(type==null||userId==null||attendanceId==null||actualAtEpochS==null||actualAtEpochS<0||displayName==null||displayName.isBlank())
                throw new IllegalArgumentException("INVALID_QR_SUCCESS");
        } else if(type!=null||actualAtEpochS!=null||displayName!=null||attendanceId!=null
                ||(code==Code.INVALID_QR&&userId!=null)|| (code!=Code.INVALID_QR&&userId==null))
            throw new IllegalArgumentException("INVALID_QR_REJECTION");
    }
    public static QrPunchResult reject(Code code,Long userId){return new QrPunchResult(code,null,userId,null,null,null);}
    @Override public String toString(){return "QrPunchResult["+code+"]";}
}
