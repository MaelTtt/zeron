-- The sidebar's usage strip: a glance at how much of each signed-in agent's plan is used. Pressed, it
-- opens every window and when it resets.

local ds = require("@ds")
local agents = require("@account/agents")
local AgentMark = require("@ds/agent_mark")
local locale = require("@ds/locale")
local Menu = require("@ds/menu")
local progress = require("@ds/progress")
local provider_card = require("@ds/provider_card")
local policy = require("@app/screens/shell/usage_policy")

local M = {}

type Window = policy.Window
type Login = policy.Login

local LABELS = { Session = "ds.provider_card.session", Week = "ds.provider_card.week", Month = "shell.usage.month" }

local REFRESH_MS = 5 * 60 * 1000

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
			tone = policy.tone(w.used),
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

local function glance(login: Login): Node
	local brief = policy.brief(login)
	local bars: { any } = { grow = 1, min_w = 0, gap = 3, justify = "center" }
	for _, used in brief.bars do
		table.insert(bars, progress.ProgressBar { value = function(): number
			return used
		end, tone = policy.tone(used), size = "thin", w_full = true, label = login.name })
	end
	local tone = policy.tone(brief.fullest)
	return ui.row {
		w_full = true,
		items = "center",
		gap = "$space.2",
		AgentMark { label = login.name, mark = policy.mark(login), size = 14, bare = true },
		ui.column(bars),
		ui.text {
			if brief.bars[1] then `{math.floor(brief.bars[1] * 100 + 0.5)}%` else "–",
			shrink = 0,
			tabular = true,
			text_size = "$font.size.xs",
			line_height = "$font.line.xs",
			color = if tone == "accent" then "$text.secondary" else `$zeron.tone.{tone}.ink`,
		},
	}
end

M.Strip = ui.component(function(p: { height: number, opacity: any }): Node
	local open = ui.use_state(false)
	agents.watch_device("")
	ui.every(REFRESH_MS, function()
		if ui.window.active:peek() ~= false then
			agents.refresh_device("")
		end
	end)
	local logins = ui.computed(function(): { Login }
		return policy.logins(agents.on_device:get()[""])
	end)
	return ui.menu(Menu.panel {
		open = open,
		placement = { side = "top", align = "start", offset = 6 },
		w = 280,
		anchor = ui.row {
			role = "button",
			label = ui.t("shell.usage.title"),
			w_full = true,
			h = p.height,
			px = "$space.2",
			gap = "$space.3",
			items = "center",
			rounded = "$radius.lg",
			cursor = "pointer",
			opacity = p.opacity,
			bg = function(): string
				return if open:get() then "$hover" else "#00000000"
			end,
			hover = { bg = "$hover" },
			active = { bg = "$pressed" },
			on_click = function()
				open:set(not open:peek())
				agents.refresh_device("")
			end,
			ui.show(function(): boolean
				return #logins:get() == 0
			end, small { ui.t("shell.usage.title") }),
			ui.each(logins, function(_l: Login, i: number, row: State<Login>): Node
				return ui.row {
					grow = 1,
					basis = 0,
					min_w = 0,
					gap = "$space.3",
					items = "center",
					if i > 1 then ui.div { w = 1, h = 12, shrink = 0, bg = "$border" } else nil,
					ui.presence(function(): Login
						return row:get()
					end, glance, { grow = 1, min_w = 0 }),
				}
			end, {
				key = function(l: Login): string
					return l.id
				end,
				direction = "row",
				w_full = true,
				gap = "$space.3",
				items = "center",
			}),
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
