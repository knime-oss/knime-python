<script setup lang="ts">
import { type Ref, nextTick, onMounted, ref, watch } from "vue";
import * as monaco from "monaco-editor";

import { type MenuItem } from "@knime/components";
import {
  KdsButton,
  KdsTabBar,
  type KdsTabBarItem,
} from "@knime/kds-components";
import {
  type ConsoleHandler,
  type GenericNodeSettings,
  OutputConsole,
  ScriptingEditor,
  type SettingsMenuItem,
  consoleHandler,
  editor,
  initConsoleEventHandler,
  setConsoleHandler,
} from "@knime/scripting-editor";
import SettingsIcon from "@knime/styles/img/icons/cog.svg";
import FileCogIcon from "@knime/styles/img/icons/file-cog.svg";
import FileTextIcon from "@knime/styles/img/icons/file-text.svg";

import EnvironmentSettings from "@/components/EnvironmentSettings.vue";
import LastActionStatus from "@/components/LastActionStatus.vue";
import PythonEditorControls from "@/components/PythonEditorControls.vue";
import PythonViewPreview from "@/components/PythonViewPreview.vue";
import PythonWorkspace from "@/components/PythonWorkspace.vue";
import {
  getPythonInitialData,
  pythonScriptingService,
} from "@/python-scripting-service";
import { useExecutableSelectionStore, useSessionStatusStore } from "@/store";

const menuItems: MenuItem[] = [
  {
    text: "Set Python environment",
    icon: SettingsIcon,
    showSettingsPage: true,
    title: "Select Environment",
    separator: true,
  } as SettingsMenuItem,
  {
    text: "KNIME Documentation",
    icon: FileTextIcon,
    href: "https://docs.knime.com/latest/python_installation_guide/index.html#_introduction",
  } as MenuItem,
  {
    text: "KNIME Python Script API",
    icon: FileCogIcon,
    href: "https://knime-python.readthedocs.io/en/stable/script-api.html",
  } as MenuItem,
];

const currentSettingsMenuItem: Ref<SettingsMenuItem | null> = ref(null);

const onMenuItemClicked = ({ item }: { item: SettingsMenuItem }) => {
  currentSettingsMenuItem.value = item;
};

const mainEditorState = editor.useMainCodeEditorStore();

// Use 4 spaces instead of tabs
watch(
  () => mainEditorState.value?.editorModel,
  (newEditorModel) => {
    newEditorModel?.updateOptions({
      tabSize: 4,
      insertSpaces: true,
    });
  },
);

watch(
  () => mainEditorState.value?.editor.value,
  (newEditor) => {
    // Replace tabs by spaces on paste
    newEditor?.onDidPaste(() => {
      newEditor?.getAction("editor.action.indentationToSpaces")?.run();
    });

    // Register respective commands to run script and selected lines
    newEditor?.addCommand(
      // eslint-disable-next-line no-bitwise
      monaco.KeyMod.Shift | monaco.KeyCode.Enter,
      () => {
        if (newEditor?.hasTextFocus()) {
          pythonScriptingService.runScript();
        }
      },
    );

    newEditor?.addCommand(
      // eslint-disable-next-line no-bitwise
      monaco.KeyMod.Shift | monaco.KeyMod.CtrlCmd | monaco.KeyCode.Enter,
      () => {
        if (newEditor?.hasTextFocus()) {
          pythonScriptingService.runSelectedLines();
        }
      },
    );
  },
);

// Connect to the language server
watch(
  () => mainEditorState.value?.editorModel,
  () => pythonScriptingService.connectToLanguageServer(),
);

const initialData = getPythonInitialData();

// Register the completion items for the inputs
pythonScriptingService.registerInputCompletions();

const executableSelection = useExecutableSelectionStore();
const toSettings = (commonSettings: GenericNodeSettings) => ({
  ...commonSettings,
  executableSelection:
    executableSelection.livePrefValue ?? executableSelection.id,
});

// Right pane tab bar - only show if preview is available
const hasPreview = initialData.hasPreview;
type RightPaneTabValue = "workspace" | "preview";
const rightPaneActiveTab = ref<RightPaneTabValue>("workspace");
const rightPaneOptions: KdsTabBarItem[] = [
  {
    id: "workspace",
    value: "workspace",
    panelId: "workspace",
    label: "Temporary values",
    accessory: {
      type: "icon",
      name: "code-block",
    },
  },
  {
    id: "preview",
    value: "preview",
    panelId: "preview",
    label: "Output preview",
    accessory: {
      type: "icon",
      name: "eye",
    },
  },
];

if (hasPreview) {
  rightPaneActiveTab.value = "preview";
}

onMounted(async () => {
  pythonScriptingService.sendLastConsoleOutput();

  pythonScriptingService.initExecutableSelection();

  if (hasPreview) {
    // wait until preview is mounted to DOM
    await nextTick();
  }
});
</script>

<template>
  <main>
    <ScriptingEditor
      :title="`Python ${hasPreview ? 'View' : 'Script'}`"
      language="python"
      file-name="main.py"
      :menu-items="menuItems"
      :to-settings="toSettings"
      :initial-pane-sizes="{
        left: 260,
        right: hasPreview ? 380 : 260,
        bottom: 300,
      }"
      :max-pane-sizes="{ right: hasPreview ? 840 : 540 }"
      :additional-bottom-pane-tab-content="[
        {
          slotName: 'bottomPaneTabSlot:console',
          label: 'Console',
          associatedControlsSlotName: 'bottomPaneTabControlsSlot:console',
        },
      ]"
      @menu-item-clicked="onMenuItemClicked"
    >
      <template #settings-title>
        {{ currentSettingsMenuItem?.title }}
      </template>
      <template #settings-content>
        <EnvironmentSettings
          v-if="currentSettingsMenuItem?.title === 'Select Environment'"
        />
      </template>
      <template #code-editor-controls>
        <PythonEditorControls />
      </template>
      <template #right-pane>
        <div v-if="hasPreview" id="right-pane">
          <KdsTabBar
            v-model="rightPaneActiveTab"
            class="tab-bar"
            size="small"
            :tabs="rightPaneOptions"
            :full-width="true"
            :disabled="false"
          />
          <div id="right-pane-content">
            <PythonWorkspace v-show="rightPaneActiveTab === 'workspace'" />
            <PythonViewPreview v-show="rightPaneActiveTab === 'preview'" />
          </div>
        </div>
        <PythonWorkspace v-if="!hasPreview" />
      </template>
      <template #bottom-pane-status-label>
        <LastActionStatus />
      </template>
      <template #bottomPaneTabSlot:console>
        <OutputConsole
          class="console"
          @console-created="
            (console: ConsoleHandler) => {
              setConsoleHandler(console);
              initConsoleEventHandler();
              if (!useSessionStatusStore().isRunningSupported) {
                console.writeln({
                  warning:
                    'Missing input data. Connect all input ports and execute preceding nodes to enable script execution.',
                });
              }
            }
          "
        />
      </template>
      <template #bottomPaneTabControlsSlot:console>
        <KdsButton
          :destructive="false"
          :disabled="false"
          size="medium"
          ariaLabel="Clear console"
          leading-icon="trash"
          variant="transparent"
          @click="consoleHandler.clear"
        />
      </template>
    </ScriptingEditor>
  </main>
</template>

<style>
@import url("@knime/styles/css");
@import url("@knime/kds-styles/kds-variables.css");
@import url("@knime/kds-styles/kds-legacy-theme.css");
</style>

<style scoped lang="postcss">
#right-pane {
  display: flex;
  flex-direction: column;
  min-width: 0;
  height: 100%;
  overflow-x: hidden;
}

#right-pane-content {
  flex-grow: 1;
}

.tab-bar {
  margin-top: var(--kds-spacing-container-0-5x);
  margin-right: var(--kds-spacing-container-0-5x);
  margin-left: var(--kds-spacing-container-0-5x);
}

.console {
  margin-top: var(--kds-spacing-container-0-5x);
  margin-left: var(--kds-spacing-container-0-5x);
}
</style>
