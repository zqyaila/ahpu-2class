/** 活动列表项（接口返回全小写字段） */
export interface Activity {
  acid: string
  _id?: string
  name: string
  zzmc?: string        // 主办组织
  sqdw?: string
  hdjbmc?: string      // 校级/院级/班级
  hdlx?: string
  ekey?: string        // 五育标签，如 "正 德"
  kcdm?: string
  hdxs?: number        // 学时
  mxdx?: string        // 面向对象：全体学生/内部成员/自定义
  xq?: string          // 校区
  location?: string
  logo?: string
  hb?: string          // 海报
  body?: string
  startdatetime?: string
  enddatetime?: string
  enrolstartdatetime?: string
  enrolenddatetime?: string
  createdatetime?: string
  pubdatetime?: string
  bmcount?: number     // 已报名人数
  bmrs?: number        // 名额上限，0=不限
  browse?: number
  hot?: number
  hotrank?: number
  acstatus?: number
  team?: number
  show?: number
  /** 前端派生 */
  hdzt?: 'unStart' | 'working' | 'end'
}

/** 报名名单项 */
export interface MemberItem {
  XH: string
  SPZTM: '0' | '1' | '2'
  SPZT: string
  BMR: string
}

/** 活动详情顶层 */
export interface ActivityDetail {
  userInHbList: boolean
  ac: Record<string, any>
  process: any[]
  hbEndTime: string | null
  star: number
  fqr: { NAME: string; VALUE: string }[]
  zdls: { NAME: string; VALUE: string }[]
  hbMaxNum: number
  SUBSCRIBE: number
  canEnroll: string
  target: string[]
  hbCount: number
  member: MemberItem[]
  credit: any[]
  isEnableHb: number
}

export interface ApiResp<T = any> {
  code: number
  msg: string
  data: T
  log: any
}

export interface Account {
  id: string          // 与 uid 相同
  uid: string
  cookie: string
  name?: string
  xh?: string
  phone?: string
  avatar?: string
  /** 专业（接口 zy 字段） */
  major?: string
  /** 学院：由专业推断或用户手选，用于活动筛选（可多选） */
  colleges?: string[]
  /** 旧字段，仅用于兼容历史数据 */
  college?: string
  lastActive: number
}

export interface AppSettings {
  /** 我的学院/专业关键词，用于过滤 target */
  college: string
  /** 校区筛选，空数组=不限 */
  xq: string[]
  /** 面向对象筛选，空数组=不限 */
  mxdx: string[]
  /** 前台刷新间隔（秒） */
  refreshForeground: number
  /** 后台刷新间隔（分钟） */
  refreshBackground: number
  /** 通知开关 */
  notifyEnrolStart: boolean
  notifyActStart: boolean
  /** 默认提前量（分钟） */
  enrolLeadMinutes: number
  actLeadMinutes: number
  /** 列表是否启用筛选 */
  filterEnabled: boolean
  theme: 'light' | 'dark' | 'auto'
}
