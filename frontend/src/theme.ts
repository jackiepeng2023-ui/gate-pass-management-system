import type { ThemeConfig } from 'antd'

const FONT =
  "'Noto Sans TC', 'PingFang TC', 'Microsoft JhengHei', 'Heiti TC', system-ui, -apple-system, 'Segoe UI', sans-serif"

/** 前台（經辦）藍色、後台（主管、警衛、總務）綠色，其餘設定共用。 */
export function themeFor(area: 'front' | 'back'): ThemeConfig {
  const primary = area === 'back' ? '#0e8a5a' : '#1d5fd6'
  return {
    token: {
      colorPrimary: primary,
      colorLink: primary,
      colorText: '#1b2433',
      colorTextSecondary: '#5b6677',
      colorBorder: '#cfd6e1',
      colorBorderSecondary: '#e4e9f0',
      colorBgLayout: '#f3f5f9',
      colorError: '#b3261e',
      colorErrorBg: '#fce8e6',
      colorErrorBorder: '#f1b5b0',
      colorSuccess: '#0b7a4e',
      colorSuccessBg: '#e3f5ec',
      colorSuccessBorder: '#a8dcc0',
      colorWarning: '#9a5b00',
      colorWarningBg: '#fdf3dc',
      colorWarningBorder: '#eed39a',
      colorInfo: primary,
      colorInfoBg: area === 'back' ? '#e7f5ee' : '#eaf1fd',
      colorInfoBorder: area === 'back' ? '#a8dcc0' : '#b7cff7',
      borderRadius: 6,
      fontFamily: FONT,
      fontSize: 14,
      controlHeight: 36,
    },
    components: {
      Table: { headerBg: '#f7f9fc', headerColor: '#5b6677', rowHoverBg: area === 'back' ? '#f0f8f4' : '#f2f6fd' },
      Button: { fontWeight: 500 },
      Form: { labelColor: '#1b2433', itemMarginBottom: 18 },
    },
  }
}
