local M = {}

export type Window = { label: string, used: number, resets: number? }
export type Login = { id: string, name: string, plan: string, error: string?, windows: { Window } }

local NAMES = { ["claude-code"] = "Claude", droid = "Factory Droid", codex = "Codex", cursor = "Cursor", grok = "Grok", devin = "Devin", antigravity = "Antigravity" }
local ORDER = { "claude-code", "droid", "codex", "cursor", "grok", "devin", "antigravity" }

function M.logins(device: { [string]: { any } }?): { Login }
	local out: { Login } = {}
	for _, harness in ORDER do
		for _, a in (device or {})[harness] or {} do
			if a.active and (#a.windows > 0 or a.error) then
				table.insert(out, { id = `{harness}:{a.id}`, name = NAMES[harness], plan = a.plan, error = a.error, windows = a.windows })
			end
		end
	end
	return out
end

return M
