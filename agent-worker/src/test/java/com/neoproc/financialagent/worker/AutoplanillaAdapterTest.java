package com.neoproc.financialagent.worker;

import com.neoproc.financialagent.worker.portal.PortalDescriptor;
import com.neoproc.financialagent.worker.portal.PortalDescriptorLoader;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit coverage for the AutoPlanilla multi-planilla wiring: the adapter turns
 * the resolved planilla list into the {@code forEach} list binding, and the
 * descriptor loops that binding by stable id.
 */
class AutoplanillaAdapterTest {

    private final AutoplanillaAdapter adapter = new AutoplanillaAdapter();

    @Test
    void beforeSteps_buildsPlanillasListBindingFromJson() {
        Map<String, String> bindings = new HashMap<>();
        bindings.put("params.planillasJson",
                "[{\"id\":\"1051\",\"name\":\"FEUJI Costa Rica USD\"},{\"id\":\"1052\"}]");
        putPeriod(bindings);
        Map<String, List<Map<String, String>>> listBindings = new HashMap<>();

        adapter.beforeSteps(null, null, bindings, listBindings, null, new RunManifest());

        List<Map<String, String>> rows = listBindings.get("params.planillas");
        assertEquals(2, rows.size());
        assertEquals("1051", rows.get(0).get("id"));
        assertEquals("FEUJI Costa Rica USD", rows.get(0).get("name"));
        assertEquals("1052", rows.get(1).get("id"));
        assertNull(rows.get(1).get("name"), "name is omitted when the planilla has no label");
    }

    @Test
    void beforeSteps_singularFallbackFromPlanillaId() {
        // CLI / legacy single-planilla path: no planillasJson, just the id.
        Map<String, String> bindings = new HashMap<>();
        bindings.put("params.planillaId", "1051");
        bindings.put("params.planillaName", "FEUJI Costa Rica USD");
        putPeriod(bindings);
        Map<String, List<Map<String, String>>> listBindings = new HashMap<>();

        adapter.beforeSteps(null, null, bindings, listBindings, null, new RunManifest());

        List<Map<String, String>> rows = listBindings.get("params.planillas");
        assertEquals(1, rows.size());
        assertEquals("1051", rows.get(0).get("id"));
    }

    @Test
    void beforeSteps_bindsPeriodAsDayMonthYearForTheDateFields() {
        // The CCSS report's Start/End Date fields are DD/MM/YYYY masks: an ISO
        // fill leaves them invalid and Generate Report stays disabled (prod
        // failure 2026-12-08, businessKey 2026-11::1051).
        Map<String, String> bindings = new HashMap<>();
        bindings.put("params.planillaId", "1051");
        putPeriod(bindings);

        adapter.beforeSteps(null, null, bindings, new HashMap<>(), null, new RunManifest());

        assertEquals("01/11/2026", bindings.get("params.fromDisplay"));
        assertEquals("30/11/2026", bindings.get("params.toDisplay"));
        assertEquals("2026-11-01", bindings.get("params.from"),
                "the ISO period stays bound for the envelope's task.period");
    }

    @Test
    void displayDate_padsDayAndMonth() {
        assertEquals("05/03/2026", AutoplanillaAdapter.displayDate("2026-03-05"));
    }

    @Test
    void descriptor_fillsDateFieldsWithDisplayBindings() throws IOException {
        PortalDescriptor d = PortalDescriptorLoader.load("autoplanilla");

        Map<String, String> fills = new HashMap<>();
        d.steps().stream()
                .filter(s -> s.action() == PortalDescriptor.Action.fill)
                .forEach(s -> fills.put(s.selector(), s.value()));

        assertEquals("${params.fromDisplay}", fills.get("role=textbox[name=\"Start Date\"]"));
        assertEquals("${params.toDisplay}", fills.get("role=textbox[name=\"End Date\"]"));
    }

    @Test
    void descriptor_turnsReportSwitchesOffBeforeDatesAndGenerate() throws IOException {
        // Compliance view re-lays the columns the scrape reads by position, and
        // "Show only changed salaries" drops rows; both must be asserted off.
        // They run before the date fills in case a toggle resets the dates.
        List<PortalDescriptor.Step> steps = PortalDescriptorLoader.load("autoplanilla").steps();

        int startDate = indexOf(steps, PortalDescriptor.Action.fill, "Start Date");
        int generate = indexOf(steps, PortalDescriptor.Action.click, "Generate Report");
        for (String label : List.of("Compliance view", "Show only changed salaries")) {
            int expectOff = indexOf(steps, PortalDescriptor.Action.expect, label);
            PortalDescriptor.Step expect = steps.get(expectOff);
            assertTrue(expect.selector().endsWith(":not(:checked)"), label + " must be asserted off");
            assertEquals(1, expect.hasCount(), label + " switch must be found exactly once");
            assertTrue(indexOf(steps, PortalDescriptor.Action.when, label) < expectOff);
            assertTrue(expectOff < startDate, label + " must be switched off before the dates are filled");
        }
        assertTrue(startDate < generate);
    }

    private static int indexOf(List<PortalDescriptor.Step> steps,
                               PortalDescriptor.Action action, String selectorFragment) {
        for (int i = 0; i < steps.size(); i++) {
            PortalDescriptor.Step s = steps.get(i);
            if (s.action() == action && s.selector() != null && s.selector().contains(selectorFragment)) {
                return i;
            }
        }
        throw new AssertionError("no " + action + " step on a selector containing " + selectorFragment);
    }

    private static void putPeriod(Map<String, String> bindings) {
        bindings.put("params.from", "2026-11-01");
        bindings.put("params.to", "2026-11-30");
    }

    @Test
    void descriptor_multiSelectLoopsForEachOverPlanillasById() throws IOException {
        PortalDescriptor d = PortalDescriptorLoader.load("autoplanilla");

        PortalDescriptor.Step forEach = d.steps().stream()
                .filter(s -> s.action() == PortalDescriptor.Action.forEach)
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "autoplanilla steps must include a forEach for multi-planilla select"));

        assertEquals("params.planillas", forEach.over());
        assertEquals("planilla", forEach.item());
        assertEquals(1, forEach.steps().size());
        assertTrue(forEach.steps().get(0).selector().contains("${planilla.id}"),
                "the looped click must select each option by the per-item planilla id (data-value)");
    }
}
