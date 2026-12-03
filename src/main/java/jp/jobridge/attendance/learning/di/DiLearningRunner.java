
package jp.jobridge.attendance.learning.di;

import org.springframework.boot.CommandLineRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("learning-di")
public class DiLearningRunner implements CommandLineRunner {

    private final DemoService service;
    private final ApplicationContext context;

    public DiLearningRunner(
            DemoService service,
            ApplicationContext context) {

        this.service = service;
        this.context = context;
    }

    @Override
    public void run(String... args) {

        System.out.println("===== LRN-03 DI学習開始 =====");

        String result = service.register("U001");

        System.out.println(result);

        DemoService bean1 =
                context.getBean(DemoService.class);

        DemoService bean2 =
                context.getBean(DemoService.class);

        System.out.println(
                "Bean登録確認: "
                + context.containsBean("demoService"));

        System.out.println(
                "取得したBeanは同じ: "
                + (bean1 == bean2));

        System.out.println(
                "注入されたBeanと同じ: "
                + (service == bean1));

        System.out.println("===== LRN-03 DI学習終了 =====");
    }
}
