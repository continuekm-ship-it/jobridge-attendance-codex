
package jp.jobridge.attendance.learning.di;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

@Repository
@Profile("learning-di")
public class DemoRepository {

    public String save(String userId) {

        return "利用者 " + userId
                + " の疑似保存が完了しました";
    }
}
