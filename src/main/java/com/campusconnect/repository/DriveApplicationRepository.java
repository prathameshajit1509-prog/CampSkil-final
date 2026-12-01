package com.campusconnect.repository;

import com.campusconnect.model.DriveApplication;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface DriveApplicationRepository extends JpaRepository<DriveApplication, Long> {
    List<DriveApplication> findByDriveId(Long driveId);
    List<DriveApplication> findByStudentEmailIgnoreCase(String studentEmail);
    Optional<DriveApplication> findByDriveIdAndStudentEmailIgnoreCase(Long driveId, String studentEmail);
    void deleteAllByDriveId(Long driveId);
    void deleteAllByStudentEmailIgnoreCase(String studentEmail);
}
