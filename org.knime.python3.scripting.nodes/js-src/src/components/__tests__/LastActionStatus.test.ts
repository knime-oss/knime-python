import { afterEach, describe, expect, it } from "vitest";
import { nextTick } from "vue";
import { mount } from "@vue/test-utils";

import { KdsLiveStatus } from "@knime/kds-components";

import { useSessionStatusStore } from "@/store";
import LastActionStatus from "../LastActionStatus.vue";

describe("LastActionStatus", () => {
  afterEach(() => {
    useSessionStatusStore().status = "IDLE";
    useSessionStatusStore().lastActionResult = undefined;
  });

  const doMount = () => mount(LastActionStatus);

  const mountAndGetLiveStatus = async () => {
    const wrapper = doMount();
    await nextTick();
    return wrapper.findComponent(KdsLiveStatus);
  };

  it("is hidden when idle", () => {
    const wrapper = doMount();
    expect(wrapper.findComponent(KdsLiveStatus).exists()).toBe(false);
  });

  it.each(["RUNNING_ALL", "RUNNING_SELECTED"] as const)(
    "shows green status with 'Running...' while %s",
    async (status) => {
      useSessionStatusStore().status = status;
      const liveStatus = await mountAndGetLiveStatus();
      expect(liveStatus.exists()).toBe(true);
      expect(liveStatus.props("label")).toBe("Running...");
      expect(liveStatus.props("status")).toBe("green");
    },
  );

  it.each([
    { result: "SUCCESS", label: "Execution successful", status: "green" },
    { result: "CANCELLED", label: "Execution cancelled", status: "red" },
    { result: "KNIME_ERROR", label: "Execution failed", status: "red" },
    { result: "FATAL_ERROR", label: "Execution failed", status: "red" },
    { result: "EXECUTION_ERROR", label: "Execution failed", status: "red" },
    { result: "RESET_FAILED", label: "Execution failed", status: "red" },
    { result: "RESET", label: "Values reset successfully", status: "green" },
  ] as const)(
    "shows $status status with '$label' on $result",
    async ({ result, label, status }) => {
      useSessionStatusStore().lastActionResult = result;
      const liveStatus = await mountAndGetLiveStatus();
      expect(liveStatus.exists()).toBe(true);
      expect(liveStatus.props("label")).toBe(label);
      expect(liveStatus.props("status")).toBe(status);
    },
  );

  it("prioritizes RUNNING status over lastActionResult", async () => {
    useSessionStatusStore().status = "RUNNING_ALL";
    useSessionStatusStore().lastActionResult = "SUCCESS";
    const liveStatus = await mountAndGetLiveStatus();
    expect(liveStatus.props("label")).toBe("Running...");
    expect(liveStatus.props("status")).toBe("green");
  });

  it("passes large size to KdsLiveStatus", async () => {
    useSessionStatusStore().lastActionResult = "SUCCESS";
    const liveStatus = await mountAndGetLiveStatus();
    expect(liveStatus.props("size")).toBe("large");
  });
});
