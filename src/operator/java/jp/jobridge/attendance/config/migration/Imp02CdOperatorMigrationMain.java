package jp.jobridge.attendance.config.migration;

import java.util.Arrays;

/** Unissued HOME CD_IT migration candidate. */
public final class Imp02CdOperatorMigrationMain {
    private static final String[] ARGUMENTS = {"--c05-cd-it", "--target=cd_it", "--environment=home"};

    private Imp02CdOperatorMigrationMain() { }

    public static void main(String[] args) {
        if (!Arrays.equals(ARGUMENTS, args)) {
            System.err.println("IMP02CD_MIGRATION_RESULT=ARGUMENTS");
            System.exit(1);
            return;
        }
        // This artifact binds only to the product's fixed, pre-console refusal for CD_IT.
        try {
            FoundationMigrationTool.main(args);
        } catch (IllegalStateException refusal) {
            if ("CD_IT_ENTRY_VERIFICATION_PENDING".equals(refusal.getMessage())) {
                System.err.println("IMP02CD_MIGRATION_RESULT=CD_IT_ENTRY_VERIFICATION_PENDING");
                System.exit(1);
                return;
            }
            throw refusal;
        }
    }
}
