package com.yitu.asset;

import static org.assertj.core.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class SvgMarkupTest {
    @Test
    void preservesVectorEffectsAndRemovesActiveContent() {
        String cleaned = new String(SvgMarkup.clean("""
                <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" viewBox="0 0 100 100">
                  <defs><linearGradient id="paint"/><filter id="soft"><feGaussianBlur stdDeviation="2"/></filter>
                    <clipPath id="clip"><rect width="40" height="40"/></clipPath><mask id="mask"><circle r="5"/></mask>
                    <path id="line" d="M1 2L9 9"/>
                  </defs>
                  <use xlink:href="#line" fill="url(#paint)" filter="url(#soft)" mask="url(#mask)" clip-path="url(#clip)"/>
                  <text x="10" y="10">主动回忆</text>
                  <circle onclick="bad()" style="fill:url(https://invalid.example/asset)" r="5"/>
                  <script>test()</script><foreignObject>not-svg-namespace</foreignObject>
                  <use href="https://invalid.example/asset"/>
                </svg>
                """), StandardCharsets.UTF_8);
        assertThat(cleaned).contains("linearGradient", "feGaussianBlur", "clipPath", "mask", "#line",
                "url(#paint)", "主动回忆").doesNotContain("onclick", "script", "foreignObject", "invalid.example");
    }

    @Test
    void rejectsDoctypeAndInvalidRoot() {
        assertThatThrownBy(() -> SvgMarkup.clean("""
                <!DOCTYPE svg [<!ENTITY remote SYSTEM "file:///ignored">]>
                <svg xmlns="http://www.w3.org/2000/svg">&remote;</svg>
                """)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> SvgMarkup.clean("<html/>")).isInstanceOf(ResponseStatusException.class);
    }
}
