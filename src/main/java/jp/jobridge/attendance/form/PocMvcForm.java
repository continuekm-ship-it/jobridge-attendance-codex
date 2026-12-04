package jp.jobridge.attendance.form;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public class PocMvcForm {

    @NotBlank(message = "利用者コードを入力してください。")
    @Pattern(
            regexp = "U[0-9]{3}",
            message = "Uから始まる3桁の数字を入力してください。")
    private String userCode;

    @NotBlank(message = "利用者氏名を入力してください。")
    @Size(
            max = 100,
            message = "利用者氏名は100文字以内で入力してください。")
    private String userName;

    public String getUserCode() {
        return userCode;
    }

    public void setUserCode(String userCode) {
        this.userCode = userCode;
    }

    public String getUserName() {
        return userName;
    }

    public void setUserName(String userName) {
        this.userName = userName;
    }
}
