package jp.jobridge.attendance.controller;

import static org.hamcrest.Matchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import jp.jobridge.attendance.dto.PocMvcResultDto;
import jp.jobridge.attendance.service.PocMvcService;

@WebMvcTest(PocMvcController.class)
@ActiveProfiles("poc-mvc")
class PocMvcControllerTest {

    private static final String URL = "/poc/mvc";

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private PocMvcService service;

    // MVC-AUTO-01
    @Test
    void getRequestDisplaysForm() throws Exception {

        mvc.perform(get(URL))
                .andExpect(status().isOk())
                .andExpect(view().name("poc/mvc-form"))
                .andExpect(model().attributeExists("form"))
                .andExpect(content().string(
                        containsString("利用者情報入力")));

        verifyNoInteractions(service);
    }

    // MVC-AUTO-02
    @Test
    void validInputDisplaysResult() throws Exception {

        when(service.processUser("U001", "利用者A"))
                .thenReturn(
                        new PocMvcResultDto("U001", "利用者A"));

        mvc.perform(post(URL)
                .param("userCode", "U001")
                .param("userName", "利用者A"))
                .andExpect(status().isOk())
                .andExpect(view().name("poc/mvc-result"))
                .andExpect(model().attributeExists("result"))
                .andExpect(content().string(
                        containsString("処理成功")))
                .andExpect(content().string(
                        containsString("U001")))
                .andExpect(content().string(
                        containsString("利用者A")));

        verify(service).processUser("U001", "利用者A");
    }

    // MVC-AUTO-03
    @Test
    void emptyCodeIsRejected() throws Exception {

        expectInvalid("", "利用者A", "userCode");
    }

    // MVC-AUTO-04
    @Test
    void invalidCodeIsRejected() throws Exception {

        expectInvalid("ABC", "利用者A", "userCode");
    }

    // MVC-AUTO-05
    @Test
    void emptyNameIsRejected() throws Exception {

        expectInvalid("U001", "", "userName");
    }

    // MVC-AUTO-06
    @Test
    void blankNameIsRejected() throws Exception {

        expectInvalid("U001", "   ", "userName");
    }

    // MVC-AUTO-07
    @Test
    void emptyCodeAndNameAreRejected() throws Exception {

        mvc.perform(post(URL)
                .param("userCode", "")
                .param("userName", ""))
                .andExpect(status().isOk())
                .andExpect(view().name("poc/mvc-form"))
                .andExpect(model().attributeHasFieldErrors(
                        "form", "userCode", "userName"));

        verifyNoInteractions(service);
    }

    // MVC-AUTO-08
    @Test
    void nameWith101CharactersIsRejected() throws Exception {

        expectInvalid("U001", "A".repeat(101), "userName");
    }

    // MVC-AUTO-09
    @Test
    void nameWith100CharactersIsAccepted() throws Exception {

        String name = "A".repeat(100);

        when(service.processUser("U001", name))
                .thenReturn(new PocMvcResultDto("U001", name));

        mvc.perform(post(URL)
                .param("userCode", "U001")
                .param("userName", name))
                .andExpect(status().isOk())
                .andExpect(view().name("poc/mvc-result"));

        verify(service).processUser("U001", name);
    }

    // MVC-AUTO-10
    @Test
    void nameWithOneCharacterIsAccepted() throws Exception {

        when(service.processUser("U001", "A"))
                .thenReturn(new PocMvcResultDto("U001", "A"));

        mvc.perform(post(URL)
                .param("userCode", "U001")
                .param("userName", "A"))
                .andExpect(status().isOk())
                .andExpect(view().name("poc/mvc-result"));

        verify(service).processUser("U001", "A");
    }

    // MVC-AUTO-11
    @Test
    void codeWithTwoDigitsIsRejected() throws Exception {

        expectInvalid("U01", "利用者A", "userCode");
    }

    // MVC-AUTO-12
    @Test
    void codeWithFourDigitsIsRejected() throws Exception {

        expectInvalid("U0001", "利用者A", "userCode");
    }

    // MVC-AUTO-13
    @Test
    void htmlTextIsEscaped() throws Exception {

        String name = "<b>test</b>";

        when(service.processUser("U001", name))
                .thenReturn(new PocMvcResultDto("U001", name));

        mvc.perform(post(URL)
                .param("userCode", "U001")
                .param("userName", name))
                .andExpect(status().isOk())
                .andExpect(view().name("poc/mvc-result"))
                .andExpect(content().string(
                        containsString("&lt;b&gt;test&lt;/b&gt;")))
                .andExpect(content().string(
                        not(containsString(name))));
    }

    // MVC-AUTO-14
    @Test
    void unexpectedFieldIsSuppressed() throws Exception {

        when(service.processUser("U001", "利用者A"))
                .thenReturn(
                        new PocMvcResultDto("U001", "利用者A"));

        mvc.perform(post(URL)
                .param("userCode", "U001")
                .param("userName", "利用者A")
                .param("role", "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(view().name("poc/mvc-result"))
                .andExpect(result -> {

                    var bindingResult =
                            (org.springframework.validation.BindingResult)
                            result.getModelAndView()
                                    .getModel()
                                    .get(
                                        "org.springframework.validation."
                                        + "BindingResult.form");

                    org.junit.jupiter.api.Assertions.assertNotNull(
                            bindingResult);

                    org.junit.jupiter.api.Assertions.assertTrue(
                            java.util.Arrays.asList(
                                    bindingResult.getSuppressedFields())
                                    .contains("role"));
                });

        verify(service).processUser("U001", "利用者A");
    }

    // MVC-AUTO-15
    @Test
    void validationErrorMessageIsDisplayed() throws Exception {

        mvc.perform(post(URL)
                .param("userCode", "ABC")
                .param("userName", "利用者A"))
                .andExpect(status().isOk())
                .andExpect(view().name("poc/mvc-form"))
                .andExpect(content().string(
                        containsString(
                            "Uから始まる3桁の数字を入力してください。")));

        verifyNoInteractions(service);
    }

    // 異常入力試験の共通処理
    private void expectInvalid(
            String code,
            String name,
            String field) throws Exception {

        mvc.perform(post(URL)
                .param("userCode", code)
                .param("userName", name))
                .andExpect(status().isOk())
                .andExpect(view().name("poc/mvc-form"))
                .andExpect(model().attributeHasFieldErrors(
                        "form", field));

        verifyNoInteractions(service);
    }
}
