package jp.jobridge.attendance.config.migration;

import java.util.Arrays;
import jp.jobridge.attendance.config.Imp02CdDatabaseEntry;

/** Unissued HOME CD_IT business candidate. */
public final class Imp02CdOperatorBusinessMain {
    private static final String[] ARGUMENTS = {"--imp02cd-business", "--environment=home", "--target=cd_it"};

    private Imp02CdOperatorBusinessMain() { }

    public static void main(String[] args) {
        if (!Arrays.equals(ARGUMENTS, args)) {
            System.err.println("IMP02CD_BUSINESS_RESULT=ARGUMENTS");
            System.exit(1);
            return;
        }
        Imp02CdDatabaseEntry.main(args);
    }
}
