
package jp.jobridge.attendance.learning.di;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class DemoServiceTest {

    @Test
    void registerReturnsSaveMessage() {

        // Arrange：準備
        DemoRepository repository =
                new DemoRepository();

        DemoService service =
                new DemoService(repository);

        // Act：実行
        String actual = service.register("U001");

        // Assert：検証
        String expected =
                "利用者 U001 の疑似保存が完了しました";

        assertEquals(expected, actual);
    }

    @Test
    void registerUsesInjectedRepository() {

        // テスト用Repository
        DemoRepository repository =
                new DemoRepository() {

            @Override
            public String save(String userId) {
                return "TEST:" + userId;
            }
        };

        DemoService service =
                new DemoService(repository);

        String actual = service.register("U002");

        assertEquals("TEST:U002", actual);
    }
}
