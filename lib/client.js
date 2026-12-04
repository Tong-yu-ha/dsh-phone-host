/**
 * dsh-phone-host — client half.
 *
 * Registers a "随身终端" tab under Settings → Plugins. The tab shows the live
 * connection QR code served by the local bridge loopback endpoint
 * (127.0.0.1:8789/__dsh-phone/qr.svg), so the user never needs to know an IP,
 * a hostname, a port or what Tailscale is. Scan, connected.
 */

window.__ModuleLoader__.load({
  id: 'dsh-phone-host',
  factory: (require) => {
    const React = require('react')
    const h = React.createElement

    const QR_URL = 'http://127.0.0.1:8789/__dsh-phone/qr.svg'

    function PhoneConnectPanel() {
      const [qr, setQr] = React.useState('')
      const [error, setError] = React.useState('')
      const [loading, setLoading] = React.useState(true)
      const [note, setNote] = React.useState('')

      const refresh = React.useCallback(() => {
        setLoading(true)
        setError('')
        setNote('')
        fetch(QR_URL + '?t=' + Date.now())
          .then((r) => {
            if (!r.ok) throw new Error(String(r.status))
            return r.text()
          })
          .then((svg) => {
            setQr(svg)
            setLoading(false)
            setNote('已刷新')
          })
          .catch(() => {
            setError('桥接未运行：请确认 dsh-phone-host 插件已启用，或手动运行 bin\\start-bridge.cmd')
            setLoading(false)
          })
      }, [])

      React.useEffect(() => {
        refresh()
      }, [refresh])

      const linkStyle = { color: '#3cc8e6', fontSize: 12, textDecoration: 'none' }

      return h(
        'div',
        { style: { padding: '20px 8px', maxWidth: 480, color: 'inherit', lineHeight: 1.7 } },
        h('h3', { style: { margin: '0 0 4px', fontSize: 17, fontWeight: 600 } }, '随身终端'),
        h(
          'p',
          { style: { margin: '0 0 16px', color: '#8a9099', fontSize: 13 } },
          '把电脑上的 DeepSeek Harness 装进手机。扫码一次，之后打开 App 会自动连接。',
        ),

        h(
          'div',
          { style: { margin: '0 0 12px', padding: '14px 16px', border: '1px solid rgba(127,127,127,.28)', borderRadius: 12 } },
          h('div', { style: { fontSize: 13, fontWeight: 600, marginBottom: 6 } }, '① 下载手机 App'),
          h(
            'a',
            {
              href: 'https://github.com/Tong-yu-ha/dsh-phone-host/releases/latest/download/DSH-Phone.apk',
              target: '_blank',
              rel: 'noreferrer',
              style: { color: '#3cc8e6', fontSize: 14, fontWeight: 600, textDecoration: 'none' },
            },
            '下载 DSH-Phone.apk（安卓）',
          ),
          h(
            'div',
            { style: { color: '#8a9099', fontSize: 12, marginTop: 4 } },
            '如果提示「禁止安装未知应用」，点设置 → 允许这一来源 → 返回安装。iPhone 不用装，Safari 打开电脑地址即可。',
          ),
        ),

        h(
          'div',
          { style: { padding: '14px 16px', border: '1px solid rgba(127,127,127,.28)', borderRadius: 12 } },
          h('div', { style: { fontSize: 13, fontWeight: 600, marginBottom: 10 } }, '② 手机 App 点「扫一扫」，扫下面二维码'),
          qr
            ? h('div', {
                style: {
                  width: 260,
                  height: 260,
                  background: '#fff',
                  borderRadius: 14,
                  padding: 10,
                  boxSizing: 'content-box',
                },
                dangerouslySetInnerHTML: { __html: qr },
              })
            : h(
                'div',
                {
                  style: {
                    width: 260,
                    padding: '28px 16px',
                    border: '1px dashed rgba(127,127,127,.38)',
                    borderRadius: 14,
                    color: error ? '#f07171' : '#8a9099',
                    fontSize: 13,
                    lineHeight: 1.7,
                    textAlign: 'center',
                  },
                },
                error || (loading ? '正在生成二维码…' : '没有二维码'),
              ),
          h(
            'div',
            { style: { marginTop: 12, display: 'flex', gap: 10, alignItems: 'center' } },
            h(
              'button',
              {
                onClick: refresh,
                disabled: loading,
                style: {
                  padding: '8px 16px',
                  borderRadius: 9,
                  border: '1px solid rgba(127,127,127,.38)',
                  background: 'rgba(127,127,127,.14)',
                  color: 'inherit',
                  fontSize: 13,
                  cursor: loading ? 'default' : 'pointer',
                  opacity: loading ? 0.6 : 1,
                },
              },
              loading ? '刷新中…' : '刷新二维码',
            ),
            note
              ? h('span', { style: { color: '#48d597', fontSize: 12 } }, note)
              : null,
            h(
              'a',
              {
                href: QR_URL,
                target: '_blank',
                rel: 'noreferrer',
                style: { color: '#3cc8e6', fontSize: 13 },
              },
              '打开大图',
            ),
          ),
        ),

        h(
          'div',
          {
            style: {
              marginTop: 14,
              padding: '14px 16px',
              border: '1px solid rgba(127,127,127,.28)',
              borderRadius: 12,
              fontSize: 12,
              color: '#8a9099',
              lineHeight: 1.7,
            },
          },
          h(
            'div',
            { style: { fontSize: 13, fontWeight: 600, marginBottom: 6, color: 'inherit' } },
            '出门在外怎么用（可选）',
          ),
          h(
            'p',
            { style: { margin: '0 0 10px' } },
            '默认同 Wi-Fi 使用，不需要注册任何东西。想在 4G / 外面也能连：电脑和手机都装 Tailscale（免费注册一个账号），登录同一账号，然后重新扫一次二维码。',
          ),
          h(
            'div',
            { style: { display: 'flex', gap: 14, flexWrap: 'wrap' } },
            h('a', { href: 'https://play.google.com/store/apps/details?id=com.tailscale.ipn', target: '_blank', rel: 'noreferrer', style: linkStyle }, 'Android（Google Play）'),
            h('a', { href: 'https://pkgs.tailscale.com/stable/#android', target: '_blank', rel: 'noreferrer', style: linkStyle }, 'Android 官方 APK'),
            h('a', { href: 'https://apps.apple.com/app/tailscale/id1470499037', target: '_blank', rel: 'noreferrer', style: linkStyle }, 'iPhone'),
            h('a', { href: 'https://tailscale.com/download', target: '_blank', rel: 'noreferrer', style: linkStyle }, '电脑'),
          ),
        ),
      )
    }

    function apply(ctx) {
      ctx.slots.inject('settings.section', () =>
        ctx.slots.register(
          {
            name: 'settings.section',
            id: 'dsh-phone-host',
            order: 30,
            label: () => '随身终端',
          },
          PhoneConnectPanel,
        ),
      )
    }

    return {
      name: 'dsh-phone-host',
      inject: ['slots'],
      apply,
    }
  },
})
