package com.campusconnect.repository;

import com.campusconnect.model.StudentDocument;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface StudentDocumentRepository extends JpaRepository<StudentDocument, Long> {
    List<StudentDocument> findByStudentEmailIgnoreCase(String studentEmail);
    Optional<StudentDocument> findFirstByStudentEmailIgnoreCaseAndDocType(String studentEmail, String docType);
    void deleteAllByStudentEmailIgnoreCase(String studentEmail);
}
