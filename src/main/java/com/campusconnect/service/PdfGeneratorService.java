package com.campusconnect.service;

import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Font;
import com.lowagie.text.FontFactory;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.PdfWriter;
import com.campusconnect.model.OnCampusDrive;
import org.springframework.stereotype.Service;

import java.io.OutputStream;

@Service
public class PdfGeneratorService {

    public void generateDriveReport(OnCampusDrive drive, OutputStream outputStream) {
        Document document = new Document();
        try {
            PdfWriter.getInstance(document, outputStream);
            document.open();

            Font titleFont = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 16);
            Font bodyFont = FontFactory.getFont(FontFactory.HELVETICA, 12);

            document.add(new Paragraph("CampSkil - Placement Drive Report", titleFont));
            document.add(new Paragraph("----------------------------------------------------------------", bodyFont));
            document.add(new Paragraph("Company Name: " + (drive.getCompanyName() != null ? drive.getCompanyName() : "N/A"), bodyFont));
            document.add(new Paragraph("Job Profile: " + (drive.getJobProfile() != null ? drive.getJobProfile() : "N/A"), bodyFont));
            document.add(new Paragraph("Package / CTC: " + (drive.getPackageLpa() != null ? drive.getPackageLpa() : "TBA"), bodyFont));
            document.add(new Paragraph("Location: " + (drive.getLocation() != null ? drive.getLocation() : "TBA"), bodyFont));
            document.add(new Paragraph("Company Type: " + (drive.getCompanyType() != null ? drive.getCompanyType() : "General"), bodyFont));
            document.add(new Paragraph("Required Skills: " + (drive.getRequiredSkills() != null ? drive.getRequiredSkills() : "N/A"), bodyFont));
            document.add(new Paragraph("Minimum CGPA: " + (drive.getMinCgpa() != null ? drive.getMinCgpa() : "No cutoff"), bodyFont));
            document.add(new Paragraph("Eligibility Criteria: " + (drive.getEligibilityCriteria() != null ? drive.getEligibilityCriteria() : "N/A"), bodyFont));
            document.add(new Paragraph("Application Deadline: " + (drive.getDeadline() != null ? drive.getDeadline().toString() : "TBA"), bodyFont));
            document.add(new Paragraph("Interview Date: " + (drive.getInterviewDate() != null ? drive.getInterviewDate().toString() : "TBA"), bodyFont));
            document.add(new Paragraph("Status: " + (drive.getDriveStatus() != null ? drive.getDriveStatus() : "OPEN"), bodyFont));

            document.close();
        } catch (DocumentException e) {
            e.printStackTrace();
        }
    }
}