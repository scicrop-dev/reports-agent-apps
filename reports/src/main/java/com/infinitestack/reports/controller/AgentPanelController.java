package com.infinitestack.reports.controller;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import jakarta.servlet.http.HttpServletRequest;

@Controller
@RequestMapping("${infinitestack.plugin.base-path:/api/plugins/reports}")
public class AgentPanelController {

    @Value("${infinitestack.plugin.base-path:/api/plugins/reports}")
    private String pluginBasePath;

    @Value("${infinitestack.plugin.assets-path:${infinitestack.plugin.base-path}/assets}")
    private String pluginAssetsPath;

    @Value("${infinitestack.plugin.version:dev}")
    private String pluginVersion;

    @GetMapping({"", "/"})
    public String index(Model model) {
        addCommon(model);
        return "isp-index";
    }

    @GetMapping("/status")
    public String status(Model model, HttpServletRequest request) {
        addCommon(model);
        model.addAttribute("pluginStatus", "healthy");
        model.addAttribute("pluginPath", request.getRequestURI());
        return "isp-status";
    }

    /** Support ticket review, opened by ISSupport.open() from the IS support kit (back#1157). */
    @GetMapping("/support")
    public String support(Model model) {
        addCommon(model);
        return "isp-support";
    }

    private void addCommon(Model model) {
        model.addAttribute("pluginBasePath", pluginBasePath);
        model.addAttribute("pluginAssetsPath", pluginAssetsPath);
        model.addAttribute("pluginVersion", pluginVersion);
    }
}
