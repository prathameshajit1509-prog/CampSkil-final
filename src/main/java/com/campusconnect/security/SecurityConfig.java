package com.campusconnect.security;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
@Configuration public class SecurityConfig {
 @Bean public PasswordEncoder passwordEncoder() {
  return new BCryptPasswordEncoder();
 }

 @Bean public SecurityFilterChain securityFilterChain(HttpSecurity http)throws Exception{
  return http.csrf(csrf->csrf.disable())
      .headers(headers->headers.frameOptions(f->f.sameOrigin()))
      .authorizeHttpRequests(auth->auth.anyRequest().permitAll())
      .httpBasic(basic->basic.disable())
      .formLogin(form->form.disable())
      .build();
 }
}
