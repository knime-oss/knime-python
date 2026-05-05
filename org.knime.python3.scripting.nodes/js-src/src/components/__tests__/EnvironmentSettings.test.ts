import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { flushPromises, mount } from "@vue/test-utils";

import { KdsDropdown, KdsNavigation } from "@knime/kds-components";
import {
  consoleHandler,
  getScriptingService,
  initMocked,
} from "@knime/scripting-editor";

import { executableOptionsMock } from "@/__mocks__/executable-options";
import { DEFAULT_INITIAL_DATA } from "@/__mocks__/mock-data";
import { setSelectedExecutable } from "@/store";
import type { ExecutableOption } from "@/types/common";
import EnvironmentSettings from "../EnvironmentSettings.vue";

describe("EnvironmentSettings", () => {
  const executableOptions = executableOptionsMock;

  const doMount = async () => {
    const wrapper = mount(EnvironmentSettings);
    await flushPromises();
    return wrapper;
  };

  beforeEach(() => {
    initMocked({
      initialData: {
        ...DEFAULT_INITIAL_DATA,
        executableOptionsList: executableOptions as ExecutableOption[],
      },
    });
    vi.mocked(getScriptingService().sendToService).mockImplementation(
      vi.fn((methodName: string): any => {
        if (methodName === "updateExecutableSelection") {
          return Promise.resolve();
        }
        throw Error(`Method ${methodName} was not mocked but called in test`);
      }),
    );

    setSelectedExecutable({ id: "", isMissing: false });
  });

  afterEach(() => {
    vi.clearAllMocks();
  });

  it("does not display executable options if default is selected", async () => {
    const wrapper = await doMount();

    (wrapper.vm as any).selectedEnv = "default";
    await wrapper.vm.$nextTick();
    expect(wrapper.findComponent(KdsDropdown).exists()).toBeFalsy();
  });

  it("displays executable options if conda is selected", async () => {
    const wrapper = await doMount();

    (wrapper.vm as any).selectedEnv = "conda";
    await wrapper.vm.$nextTick();
    expect(wrapper.findComponent(KdsDropdown).exists()).toBeTruthy();
  });

  it("notifies backend if executable was changed", async () => {
    const consoleSpy = vi.spyOn(consoleHandler, "writeln");
    const wrapper = await doMount();

    (wrapper.vm as any).selectedEnv = "conda";
    await wrapper.vm.$nextTick();
    (wrapper.vm as any).selectedExecutableOption = "conda.environment1";
    await wrapper.vm.$nextTick();
    wrapper.unmount();
    await flushPromises();
    expect(getScriptingService().sendToService).toHaveBeenCalledWith(
      "updateExecutableSelection",
      ["conda.environment1"],
    );
    expect(consoleSpy).toHaveBeenCalledWith({
      text: "Changed python executable to /opt/homebrew/Caskroom/miniconda/base/envs/conda_environment1/bin/python",
    });
  });

  it("does not restart session if executable didn't change", async () => {
    const consoleSpy = vi.spyOn(consoleHandler, "writeln");

    const wrapper = await doMount();

    wrapper.unmount();
    await flushPromises();

    expect(consoleSpy).not.toHaveBeenCalled();
  });

  describe("error handling", () => {
    it("displays error if no executable options are available", async () => {
      // only default executable
      initMocked({
        initialData: {
          ...DEFAULT_INITIAL_DATA,
          executableOptionsList: [],
        },
      });

      const wrapper = await doMount();

      (wrapper.vm as any).selectedEnv = "conda";
      await wrapper.vm.$nextTick();
      const dropdown = wrapper.findComponent(KdsDropdown);
      expect(dropdown.props("error")).toBe(true);
      expect(dropdown.props("subText")).toContain(
        "Connect Conda Environment Propagation Node to Python Script Node",
      );
    });

    const initWithMissingExecutable = () => {
      initMocked({
        initialData: {
          ...DEFAULT_INITIAL_DATA,
          executableOptionsList: [
            executableOptionsMock[0],
            { type: "MISSING_VAR", id: "conda.environment1" },
          ],
        },
      });
    };

    it("displays error if missing executable is selected", async () => {
      initWithMissingExecutable();

      const wrapper = await doMount();

      (wrapper.vm as any).selectedEnv = "conda";
      await wrapper.vm.$nextTick();
      const dropdown = wrapper.findComponent(KdsDropdown);
      expect(dropdown.props("error")).toBe(true);
      expect(dropdown.props("subText")).toContain(
        "The currently selected flow variable is not available",
      );
    });

    it("does not restart session if selected executable is missing", async () => {
      initWithMissingExecutable();

      const wrapper = await doMount();

      (wrapper.vm as any).selectedEnv = "conda";
      await wrapper.vm.$nextTick();

      wrapper.unmount();
      await flushPromises();

      expect(getScriptingService().sendToService).not.toHaveBeenCalledWith(
        "killSession",
      );
    });
  });

  describe("navigation", () => {
    it("emits 'back' when the back nav item is selected", async () => {
      const wrapper = await doMount();

      const nav = wrapper.findComponent(KdsNavigation);
      expect(nav.exists()).toBe(true);

      nav.vm.$emit("update:modelValue", "back");
      await wrapper.vm.$nextTick();

      expect(wrapper.emitted("back")).toBeTruthy();
      expect(wrapper.emitted("back")?.length).toBe(1);
      // selection should be reverted to the previous one
      expect((wrapper.vm as any).selectedNavItem).toBe("python-environment");
    });

    it.each([
      [
        "knime-documentation",
        "https://docs.knime.com/latest/python_installation_guide/index.html#_introduction",
      ],
      [
        "knime-python-api",
        "https://knime-python.readthedocs.io/en/stable/script-api.html",
      ],
    ])(
      "configures external link via 'to' property for %s",
      async (navId, expectedUrl) => {
        const wrapper = await doMount();

        const nav = wrapper.findComponent(KdsNavigation);
        const items = nav.props("items") as { id: string; to?: string }[];
        const item = items.find((i) => i.id === navId);

        expect(item).toBeDefined();
        expect(item?.to).toBe(expectedUrl);
      },
    );
  });
});
