use std::collections::BTreeMap;

use base64::{Engine, engine::general_purpose::URL_SAFE_NO_PAD};
use zellij_tile::prelude::*;
use zellij_utils::attention::ProgramState;

const PREFIX: &str = "termuxpp://zellij/v2/";

#[derive(Default)]
struct TabBar {
    tabs: Vec<TabInfo>,
    panes: PaneManifest,
    cells: Vec<Vec<usize>>,
}

register_plugin!(TabBar);

impl ZellijPlugin for TabBar {
    fn load(&mut self, _: BTreeMap<String, String>) {
        subscribe(&[
            EventType::TabUpdate,
            EventType::PaneUpdate,
            EventType::Mouse,
            EventType::PermissionRequestResult,
        ]);
        request_permission(&[
            PermissionType::ReadApplicationState,
            PermissionType::ChangeApplicationState,
        ]);
    }

    fn update(&mut self, event: Event) -> bool {
        match event {
            Event::PermissionRequestResult(PermissionStatus::Granted) => {
                set_selectable(false);
                true
            }
            Event::TabUpdate(mut tabs) => {
                tabs.sort_by_key(|tab| tab.position);
                self.tabs = tabs;
                true
            }
            Event::PaneUpdate(panes) => {
                self.panes = panes;
                true
            }
            Event::Mouse(Mouse::LeftClick(row, column)) => {
                if let Ok(row) = usize::try_from(row) {
                    if row == 0 && column == 0 && !self.cells.is_empty() {
                        new_tab::<&str>(None, None);
                    } else if let Some(&id) = self.cells.get(row).and_then(|row| row.get(column)) {
                        if let Some(tab) = self.tabs.iter().find(|tab| tab.tab_id == id) {
                            go_to_tab(tab.position as u32);
                        }
                    }
                }
                false
            }
            _ => false,
        }
    }

    fn render(&mut self, rows: usize, columns: usize) {
        self.cells.clear();
        if self.tabs.is_empty() || columns == 0 || rows == 0 {
            return;
        }

        let mut tabs = self.tabs.iter();
        for row in 0..rows {
            let mut cells = Vec::new();
            for column in 0..columns {
                if row == 0 && column == 0 {
                    link("new", '+');
                    cells.push(usize::MAX);
                    continue;
                }
                let Some(tab) = tabs.next() else {
                    break;
                };
                let tab_panes = self
                    .panes
                    .panes
                    .get(&tab.tab_id)
                    .map(Vec::as_slice)
                    .unwrap_or(&[]);
                let (agent_state, agent_prompt, agent_app) = tab_agent(tab_panes, tab.active);
                let program = tab_panes
                    .iter()
                    .find(|pane| pane.is_focused && !pane.is_plugin)
                    .and_then(|pane| pane.terminal_command.as_deref())
                    .and_then(|command| command.split_whitespace().next())
                    .filter(|command| !command.is_empty())
                    .or(agent_app)
                    .unwrap_or_default();
                let report = format!(
                    "z{}\t{}\t{}\t{}\t{}\t{}\t{}",
                    tab.tab_id,
                    tab.position + 1,
                    u8::from(tab.active),
                    clean(program, 64),
                    agent_state,
                    clean(agent_prompt, 200),
                    clean(&tab.name, 100),
                );
                link(
                    &URL_SAFE_NO_PAD.encode(report),
                    if tab.active { '*' } else { '.' },
                );
                cells.push(tab.tab_id);
            }
            self.cells.push(cells);
            if row + 1 < rows {
                print!("\r\n");
            }
        }
    }
}

fn tab_agent(panes: &[PaneInfo], tab_active: bool) -> (&'static str, &str, Option<&str>) {
    let mut best_rank = 0u8;
    let mut best_state = "";
    let mut best_prompt = "";
    let mut best_app = None;
    for pane in panes {
        if pane.is_plugin {
            continue;
        }
        let Some(record) = pane
            .program_status
            .iter()
            .filter(|r| r.state.is_some())
            .max_by_key(|r| r.updated_ms)
        else {
            continue;
        };
        let (rank, state) = match record.state.unwrap() {
            ProgramState::Idle => (1, "idle"),
            ProgramState::Working => (2, "working"),
            ProgramState::Done if tab_active || pane.attention.seen => (1, "idle"),
            ProgramState::Done => (3, "done"),
            ProgramState::Error => (4, "error"),
            ProgramState::Blocked => (5, "waiting"),
        };
        if rank > best_rank {
            best_rank = rank;
            best_state = state;
            best_prompt = record.msg.as_deref().unwrap_or("");
            best_app = record.app.as_deref().filter(|app| !app.is_empty());
        }
    }
    (best_state, best_prompt, best_app)
}

fn clean(text: &str, limit: usize) -> String {
    text.chars()
        .take(limit)
        .map(|ch| if ch.is_control() { ' ' } else { ch })
        .collect()
}

fn link(payload: &str, label: char) {
    print!("\x1b]8;;{PREFIX}{payload}\x07{label}\x1b]8;;\x07");
}
