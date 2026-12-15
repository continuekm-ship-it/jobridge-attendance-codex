package jp.jobridge.attendance.model;

/** 永続端末行の不変値。資格の原文・受付停止状態は含めない。 */
public record Terminal(long id,String terminalName,String tokenHash,boolean active,
        long issuedAtEpochMs,long expiresAtEpochMs,long registeredByStaffId,
        Long revokedAtEpochMs,Long revokedByStaffId,long version) {
    public Terminal {
        if(id<=0||!validName(terminalName)||!validHash(tokenHash)||issuedAtEpochMs<0
                ||expiresAtEpochMs<=issuedAtEpochMs||registeredByStaffId<=0||version<=0
                ||(active&&(revokedAtEpochMs!=null||revokedByStaffId!=null))
                ||(!active&&(revokedAtEpochMs==null||revokedByStaffId==null))
                ||(revokedAtEpochMs!=null&&revokedAtEpochMs<issuedAtEpochMs)
                ||(revokedByStaffId!=null&&revokedByStaffId<=0))
            throw new IllegalArgumentException("INVALID_TERMINAL_ROW");
    }
    public static boolean validName(String name){
        return name!=null&&!name.isBlank()&&name.equals(name.strip())&&name.codePointCount(0,name.length())<=100
                &&name.codePoints().noneMatch(c->Character.isISOControl(c)||c>=0xd800&&c<=0xdfff);
    }
    public static boolean validHash(String hash){return hash!=null&&hash.matches("[0-9a-f]{64}");}
    @Override public String toString(){return "Terminal[REDACTED]";}
}
