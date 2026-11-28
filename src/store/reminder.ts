export interface Reminder {
  acid: string
  name: string
  enrolStart?: string
  actStart?: string
  /** 提前量（分钟） */
  enrolLead: number
  actLead: number
  enrolOn: boolean
  actOn: boolean
  createdAt: number
}

const KEY = 'erke.reminders.v1'

function readAll(): Record<string, Reminder> {
  try {
    return JSON.parse(localStorage.getItem(KEY) || '{}') || {}
  } catch {
    return {}
  }
}

function writeAll(map: Record<string, Reminder>) {
  localStorage.setItem(KEY, JSON.stringify(map))
}

export function getReminder(acid: string): Reminder | null {
  return readAll()[acid] || null
}

export function saveReminder(acid: string, r: Omit<Reminder, 'createdAt'> | null) {
  const all = readAll()
  if (!r) {
    delete all[acid]
  } else {
    all[acid] = { ...r, createdAt: Date.now() }
  }
  writeAll(all)
}

export function allReminders(): Reminder[] {
  return Object.values(readAll()).sort((a, b) => b.createdAt - a.createdAt)
}

export function removeReminder(acid: string) {
  saveReminder(acid, null)
}
