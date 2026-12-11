package com.rta.dignify.repository;

import com.rta.dignify.domain.User;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {
    boolean existsByNickname(String nickname);

    /** 구글 로그인이 기존 계정을 찾아 연결할 때 쓴다. email은 unique라 결과는 최대 1건. */
    Optional<User> findByEmail(String email);

    /// 같은 유저의 요청을 한 줄로 세운다(픽 중복 게시 판정). 트랜잭션이 끝나야 풀린다.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM User u WHERE u.id = :id")
    Optional<User> findByIdForUpdate(@Param("id") Long id);
}
