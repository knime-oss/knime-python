import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { nextTick, ref } from "vue";
import { VueWrapper, flushPromises, mount } from "@vue/test-utils";

import { KdsButton } from "@knime/kds-components";
import { editor, getScriptingService } from "@knime/scripting-editor";

import { useSessionStatusStore } from "@/store";
import PythonEditorControls from "../PythonEditorControls.vue";

describe("PythonEditorControls", () => {
  const doMount = async ({ props } = { props: {} }) => {
    vi.mocked(getScriptingService().sendToService).mockImplementation(() => {
      return Promise.resolve({
        status: "SUCCESS",
        description: "mocked execution info",
      });
    });

    editor.useMainCodeEditorStore().value = {
      text: ref("myScript"),
      selection: ref(""),
      selectedLines: ref("mySelectedLines"),
    } as any;

    const wrapper = mount(PythonEditorControls, { props });
    await flushPromises(); // to wait for PythonEditorControls.onMounted to finish
    return { wrapper };
  };

  const doMountAndGetButtons = async () => {
    const wrapper = (await doMount()).wrapper;
    const buttons = wrapper.findAllComponents(KdsButton);
    const runSelectedButton = buttons.at(0)!;
    const runAllButton = buttons.at(1)!;
    return { wrapper, runSelectedButton, runAllButton };
  };

  const setValidEditorSelection = async () => {
    // simulate valid selection for run selected lines button
    // @ts-expect-error selection is not readonly in the test
    editor.useMainCodeEditorStore().value!.selection.value =
      "this is a valid, non-empty selection";
    await nextTick();
  };

  const clearEditorSelection = async () => {
    // simulate valid selection for run selected lines button
    // @ts-expect-error selection is not readonly in the test
    editor.useMainCodeEditorStore().value!.selection.value = "";
    await nextTick();
  };

  beforeEach(() => {
    vi.useFakeTimers({ toFake: ["nextTick"] });
    useSessionStatusStore().status = "IDLE";
  });

  afterEach(() => {
    vi.restoreAllMocks();
    vi.clearAllTimers();
  });

  it("renders controls", async () => {
    const { wrapper } = await doMount();
    expect(wrapper.find(".run-all-button").exists()).toBeTruthy();
    expect(wrapper.find(".run-selected-button").exists()).toBeTruthy();
  });

  describe("script execution", () => {
    let wrapper: VueWrapper;

    beforeEach(async () => {
      useSessionStatusStore().isRunningSupported = true;
      wrapper = (await doMount()).wrapper;
      await setValidEditorSelection();
    });

    it("starts new python process and executes script when clicking on run all button", async () => {
      const runAllButton = wrapper.find(".run-all-button");
      await runAllButton.trigger("click");
      vi.runAllTimers();
      await flushPromises();
      expect(getScriptingService().sendToService).toHaveBeenNthCalledWith(
        1,
        "runScript",
        ["myScript"],
      );
      expect(useSessionStatusStore().status).toBe("RUNNING_ALL");
    });

    it("executes selected lines in current python session when clicking on run selected lines button", async () => {
      const runSelectedButton = wrapper.find(".run-selected-button");
      await runSelectedButton.trigger("click");
      vi.runAllTimers();
      await flushPromises();
      expect(getScriptingService().sendToService).toHaveBeenNthCalledWith(
        1,
        "runInExistingSession",
        ["mySelectedLines"],
      );
      expect(useSessionStatusStore().status).toBe("RUNNING_SELECTED");
    });

    it("cancels script execution when clicking button during execution", async () => {
      vi.mocked(getScriptingService().sendToService).mockImplementation(() => {
        return new Promise(() => {}); // never resolves to keep running state
      });
      const buttons = wrapper.findAllComponents(KdsButton);
      const runSelectedButton = buttons.at(0)!;
      runSelectedButton.vm.$emit("click");
      await nextTick();
      runSelectedButton.vm.$emit("click");
      vi.runAllTimers();
      await flushPromises();
      expect(getScriptingService().sendToService).toHaveBeenNthCalledWith(
        1,
        "runInExistingSession",
        ["mySelectedLines"],
      );
      expect(getScriptingService().sendToService).toHaveBeenNthCalledWith(
        2,
        "killSession",
      );
    });
  });

  describe("button texts", () => {
    let runAllButton: VueWrapper<InstanceType<typeof KdsButton>>,
      runSelectedButton: VueWrapper<InstanceType<typeof KdsButton>>;

    beforeEach(async () => {
      const buttons = await doMountAndGetButtons();
      runAllButton = buttons.runAllButton;
      runSelectedButton = buttons.runSelectedButton;
      await setValidEditorSelection();
    });

    it("displays correct labels when no script is running", () => {
      expect(runAllButton.text()).toContain("Run all");
      expect(runSelectedButton.text()).toContain("Run selected lines");
    });

    it("displays cancel label when run all button is clicked", async () => {
      await runAllButton.trigger("click");
      expect(runAllButton.text()).toContain("Cancel");
      expect(runSelectedButton.text()).toContain("Run selected lines");
    });

    it("displays cancel label when run selected lines button is clicked", async () => {
      await runSelectedButton.trigger("click");
      expect(runSelectedButton.text()).toContain("Cancel");
      expect(runAllButton.text()).toContain("Run all");
    });
  });

  describe("input availability", () => {
    it("run buttons are enabled when inputs are available", async () => {
      useSessionStatusStore().isRunningSupported = true;
      const { runAllButton, runSelectedButton } = await doMountAndGetButtons();

      await setValidEditorSelection();

      expect(runAllButton.props().disabled).toBeFalsy();
      expect(runSelectedButton.props().disabled).toBeFalsy();
    });

    it("run buttons are disabled when inputs are missing", async () => {
      useSessionStatusStore().isRunningSupported = false;
      const { runAllButton, runSelectedButton } = await doMountAndGetButtons();
      expect(runAllButton.props().disabled).toBeTruthy();
      expect(runSelectedButton.props().disabled).toBeTruthy();
    });
  });

  describe("run selected lines button", () => {
    beforeEach(() => {
      useSessionStatusStore().isRunningSupported = true;
      clearEditorSelection();
    });

    it("run selected lines button is disabled if selection has length 0", async () => {
      const { runSelectedButton } = await doMountAndGetButtons();
      expect(runSelectedButton.props().disabled).toBeTruthy();
    });

    it("run selected lines button is enabled if selection has length > 0", async () => {
      const { runSelectedButton } = await doMountAndGetButtons();
      await setValidEditorSelection();
      expect(runSelectedButton.props().disabled).toBeFalsy();
    });

    it("cancel is enabled without selection when running selected", async () => {
      const { runSelectedButton } = await doMountAndGetButtons();
      useSessionStatusStore().status = "RUNNING_SELECTED";
      await nextTick();
      expect(runSelectedButton.props().disabled).toBeFalsy();
      expect(runSelectedButton.text()).toContain("Cancel");
    });

    it("cancel is enabled without selection when running all", async () => {
      const { runAllButton } = await doMountAndGetButtons();
      useSessionStatusStore().status = "RUNNING_ALL";
      await nextTick();
      expect(runAllButton.props().disabled).toBeFalsy();
      expect(runAllButton.text()).toContain("Cancel");
    });
  });
});
