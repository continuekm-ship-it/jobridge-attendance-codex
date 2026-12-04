package jp.jobridge.attendance.service;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import jp.jobridge.attendance.dto.PocMvcResultDto;

@Service
@Profile("poc-mvc")
public class PocMvcService {

    public PocMvcResultDto getSampleUser() {
        return new PocMvcResultDto(
                "U001",
                "テスト利用者A");
    }

    public PocMvcResultDto processUser(
            String userCode,
            String userName) {

        return new PocMvcResultDto(
                userCode,
                userName);
    }
}
