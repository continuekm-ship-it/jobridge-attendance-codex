
package jp.jobridge.attendance.learning.di;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

@Service
@Profile("learning-di")
public class DemoService {

    private final DemoRepository repository;

    public DemoService(DemoRepository repository) {
        this.repository = repository;
    }

    public String register(String userId) {

        return repository.save(userId);
    }
}
