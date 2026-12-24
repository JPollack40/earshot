import { SHORTCUTS } from "../shortcuts";
import { Sheet } from "./common";

// Phase 22: the "?" sheet.
export function ShortcutsSheet({ onClose }: { onClose: () => void }) {
  return (
    <Sheet className="shortcuts" label="Keyboard shortcuts" onClose={onClose}>
        <div className="sheet-title">Keyboard shortcuts</div>
        <table>
          <tbody>
            {SHORTCUTS.map((s) => (
              <tr key={s.action}>
                <td>
                  {s.keys.map((k) => (
                    <kbd key={k}>{k}</kbd>
                  ))}
                </td>
                <td>{s.label}</td>
              </tr>
            ))}
          </tbody>
        </table>
        <button className="text" onClick={onClose}>
          Close
        </button>
    </Sheet>
  );
}
