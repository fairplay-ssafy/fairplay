package com.fairplay.user;

import com.fairplay.user.domain.User;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 시연 사용자 10명. 같은 이메일이 있으면 그 계정은 건드리지 않는다. */
@Service
@Profile("demo")
public class DemoUserSeeder {

  private static final List<DemoUser> USERS =
      List.of(
          new DemoUser("minsu", "김민수"),
          new DemoUser("jieun", "박지은"),
          new DemoUser("seoyeon", "이서연"),
          new DemoUser("junho", "최준호"),
          new DemoUser("haneul", "정하늘"),
          new DemoUser("doyun", "강도윤"),
          new DemoUser("seoa", "윤서아"),
          new DemoUser("hyunwoo", "장현우"),
          new DemoUser("subin", "임수빈"),
          new DemoUser("jiho", "한지호"));

  private final UserRepository userRepository;
  private final PasswordEncoder passwordEncoder;
  private final Clock clock;
  private final String password;

  public DemoUserSeeder(
      UserRepository userRepository,
      PasswordEncoder passwordEncoder,
      Clock clock,
      @Value("${fairplay.demo.password}") String password) {
    this.userRepository = userRepository;
    this.passwordEncoder = passwordEncoder;
    this.clock = clock;
    this.password = password;
  }

  @Transactional
  public void seed() {
    LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    for (DemoUser demo : USERS) {
      String email = demo.id() + "@demo.fairplay";
      if (!userRepository.existsByEmail(email)) {
        userRepository.save(User.demo(email, passwordEncoder.encode(password), demo.name(), now));
      }
    }
  }

  private record DemoUser(String id, String name) {}
}
