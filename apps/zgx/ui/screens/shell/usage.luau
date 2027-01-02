-- The sidebar's usage button: how much of each signed-in agent's plan is used, and when it resets.

local ds = require("@ds")
local agents = require("@account/agents")
local locale = require("@ds/locale")
local Menu = require("@ds/menu")
local progress = require("@ds/progress")
local provider_card = require("@ds/provider_card")
local policy = require("@app/screens/shell/usage_policy")

local M = {}

type Window = policy.Window
type Login = policy.Login

local LABELS = { Session = "ds.provider_card.session", Week = "ds.provider_card.week", Month = "shell.usage.month" }

local function tone(used: number): string
	return if used >= 0.95 then "danger" elseif used >= 0.8 then "warning" else "accent"
end

local function small(props: { [any]: any }): Node
	props.text_size = "$font.size.xs"
	props.line_height = "$font.line.xs"
	props.color = props.color or "$text.tertiary"
	return ui.text(props)
end

local function meter(w: Window): Node
	local label = if LABELS[w.label] then locale.s(LABELS[w.label]) else w.label
	return ui.column {
		w_full = true,
		gap = "$space.1",
		ui.row {
			w_full = true,
			justify = "between",
			gap = "$space.2",
			small { label, color = "$text.secondary" },
			small {
				function(): string
					local words = provider_card.reset_words(w.resets)
					local used = `{math.floor(w.used * 100 + 0.5)}%`
					return if words then `{used} · {words}` else used
				end,
				tabular = true,
			},
		},
		progress.ProgressBar {
			value = function(): number
				return w.used
			end,
			tone = tone(w.used) :: any,
			size = "thin",
			w_full = true,
			label = locale.s("ds.provider_card.usage", { label = label }),
		},
	}
end

local function card(login: Login): Node
	local rows: { any } = {
		w_full = true,
		gap = "$space.2",
		ui.row {
			w_full = true,
			justify = "between",
			gap = "$space.2",
			ui.text { login.name, text_size = "$font.size.sm", line_height = "$font.line.sm", weight = "$font.weight.medium" },
			small { login.plan },
		},
	}
	for _, w in login.windows do
		table.insert(rows, meter(w))
	end
	if login.error then
		table.insert(rows, small { login.error, wrap = true })
	end
	return ui.column(rows)
end

M.Button = ui.component(function(p: { size: number, opacity: any }): Node
	local open = ui.use_state(false)
	agents.watch_device("")
	local logins = ui.computed(function(): { Login }
		return policy.logins(agents.on_device:get()[""])
	end)
	return ui.menu(Menu.panel {
		open = open,
		placement = { side = "top", align = "start", offset = 6 },
		w = 280,
		anchor = ds.IconButton {
			icon = "gauge" :: any,
			label = ui.t("shell.usage.title"),
			tooltip = function(): string
				return ui.t("shell.usage.title"):get()
			end,
			tone = "quiet",
			lit = open,
			w = p.size,
			h = p.size,
			rounded = "$radius.lg",
			opacity = p.opacity,
			on_click = function()
				open:set(not open:peek())
				agents.refresh_device("")
			end,
		},
		ui.column {
			w = 280,
			p = "$space.3",
			gap = "$space.4",
			ui.each(logins, function(_l: Login, _i: number, row: State<Login>): Node
				return ui.presence(function(): Login
					return row:get()
				end, card, { w_full = true })
			end, {
				key = function(l: Login): string
					return l.id
				end,
			}),
			ui.show(function(): boolean
				return #logins:get() == 0
			end, small { ui.t("shell.usage.empty"), wrap = true }),
		},
	})
end)

return M
