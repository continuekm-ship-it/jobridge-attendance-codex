package jp.jobridge.attendance.repository;

import java.util.List;
import java.util.Optional;
import jp.jobridge.attendance.dto.StaffSummary;
import jp.jobridge.attendance.model.StaffAccount;

/** Read contract only. No implementation or connection is provided in IMP-02A. */
public interface StaffRepository {
    Optional<StaffAccount> findById(long id);
    Optional<StaffAccount> findByLoginId(String loginId);
    List<StaffSummary> findAllSummaries();
}
