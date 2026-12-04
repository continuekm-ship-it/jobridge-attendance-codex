package jp.jobridge.attendance.controller;

import jakarta.validation.Valid;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;

import jp.jobridge.attendance.dto.PocMvcResultDto;
import jp.jobridge.attendance.form.PocMvcForm;
import jp.jobridge.attendance.service.PocMvcService;

@Controller
@Profile("poc-mvc")
public class PocMvcController {

    private final PocMvcService pocMvcService;

    public PocMvcController(PocMvcService pocMvcService) {
        this.pocMvcService = pocMvcService;
    }

    @InitBinder("form")
    public void initBinder(WebDataBinder binder) {
        binder.setAllowedFields("userCode", "userName");
    }

    @GetMapping("/poc/mvc")
    public String showForm(Model model) {

        model.addAttribute("form", new PocMvcForm());

        return "poc/mvc-form";
    }

    @PostMapping("/poc/mvc")
    public String processForm(
            @Valid @ModelAttribute("form") PocMvcForm form,
            BindingResult bindingResult,
            Model model) {

        if (bindingResult.hasErrors()) {
            return "poc/mvc-form";
        }

        PocMvcResultDto result = pocMvcService.processUser(
                form.getUserCode(),
                form.getUserName());

        model.addAttribute("result", result);

        return "poc/mvc-result";
    }
}
