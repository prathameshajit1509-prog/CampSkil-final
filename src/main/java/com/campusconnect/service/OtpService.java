package com.campusconnect.service;

import com.campusconnect.model.OtpToken;
import com.campusconnect.repository.OtpTokenRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import jakarta.mail.internet.MimeMessage;
import java.security.SecureRandom;
import java.time.LocalDateTime;

@Service
public class OtpService {

    private final OtpTokenRepository otpRepo;
    private final JavaMailSender mailSender;

    @Value("${spring.mail.from:campskil.noreply@gmail.com}")
    private String mailFrom;

    public OtpService(OtpTokenRepository otpRepo, JavaMailSender mailSender) {
        this.otpRepo = otpRepo;
        this.mailSender = mailSender;
    }

    /** Generates a 6-digit OTP, saves it, and emails it to the given address. */
    public void sendOtp(String email) {
        // Delete any previous OTPs for this email
        otpRepo.deleteAllByEmail(email);

        // Generate secure 6-digit code
        String code = String.format("%06d", new SecureRandom().nextInt(1_000_000));

        // Save OTP (expires in 5 minutes)
        OtpToken token = new OtpToken(email, code, LocalDateTime.now().plusMinutes(5));
        otpRepo.save(token);

        System.out.println("[OTP] Verification code generated for " + email + ": " + code + " (expires in 5 min)");

        // Send email
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(mailFrom, "CampSkil");
            helper.setTo(email);
            helper.setSubject("Your CampSkil Verification Code: " + code);
            helper.setText(buildEmailHtml(code), true); // true = HTML
            mailSender.send(message);
            System.out.println("[OTP] Email successfully dispatched to " + email);
        } catch (Exception e) {
            System.err.println("[OTP] Failed to deliver email to " + email + ": " + e.getMessage());
            throw new RuntimeException("Failed to send OTP email: " + e.getMessage(), e);
        }
    }

    /** Verifies the OTP. Returns true if valid, false otherwise. */
    public boolean verifyOtp(String email, String code) {
        return otpRepo.findTopByEmailOrderByIdDesc(email)
            .map(token -> {
                if (token.isUsed() || token.isExpired()) return false;
                if (!token.getCode().equals(code)) return false;
                token.setUsed(true);
                otpRepo.save(token);
                return true;
            })
            .orElse(false);
    }

    private String buildEmailHtml(String code) {
        return """
            <div style="font-family:Arial,sans-serif;max-width:440px;margin:auto;background:#0B1214;color:#E8F4F6;border-radius:14px;overflow:hidden;border:1px solid #1E3038;">
              <div style="background:#2CBCBE;padding:22px;text-align:center;">
                <h1 style="margin:0;color:#0B1214;font-size:24px;font-weight:900;letter-spacing:1px;">CampSkil</h1>
                <p style="margin:4px 0 0;color:#0B1214;font-size:12px;font-weight:600;opacity:0.85;">Email Verification</p>
              </div>
              <div style="padding:28px 20px;text-align:center;">
                <p style="font-size:14px;color:#7C9AA0;margin:0 0 16px;">Use this code to verify your account:</p>
                <table role="presentation" border="0" cellpadding="0" cellspacing="0" align="center" style="margin:0 auto;">
                  <tr>
                    <td style="background:#131E22;border:2px solid #2CBCBE;border-radius:12px;padding:12px 24px;font-family:'Courier New',Courier,monospace;font-size:24px;font-weight:900;color:#2CBCBE;letter-spacing:5px;text-align:center;white-space:nowrap;word-break:keep-all;">
                      %s
                    </td>
                  </tr>
                </table>
                <p style="font-size:12px;color:#7C9AA0;margin:18px 0 4px;">This code expires in <strong style="color:#E8F4F6;">5 minutes</strong>.</p>
                <p style="font-size:11px;color:#4B646B;margin:12px 0 0;">If you did not request this, please ignore this email.</p>
              </div>
            </div>
            """.formatted(code);
    }
}
