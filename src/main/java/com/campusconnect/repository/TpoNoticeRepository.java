package com.campusconnect.repository;

import com.campusconnect.model.TpoNotice;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface TpoNoticeRepository extends JpaRepository<TpoNotice, Long> {
    List<TpoNotice> findAllByOrderByCreatedAtDesc();
}
