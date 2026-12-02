/**
 * dsh-phone-host — client half.
 *
 * Registers a "手机连接" tab under Settings → Plugins. The tab shows the live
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

      const refresh = React.useCallback(() => {
        setLoading(true)
        setError('')
        fetch(QR_URL + '?t=' + Date.now())
          .then((r) => {
            if (!r.ok) throw new Error(String(r.status))
            return r.text()
          })
          .then((svg) => {
            setQr(svg)
            setLoading(false)
          })
          .catch(() => {
            setError('桥接未运行：请确认 dsh-phone-host 插件已启用，或手动运行 bin\\start-bridge.cmd')
            setLoading(false)
          })
      }, [])

      React.useEffect(() => {
        refresh()
      }, [refresh])

      return h(
        'div',
        { style: { padding: '20px 8px', maxWidth: 460, color: 'inherit' } },
        h('h3', { style: { margin: '0 0 6px', fontSize: 17, fontWeight: 600 } }, '手机连接'),
        h(
          'p',
          { style: { margin: '0 0 18px', color: '#8a9099', fontSize: 13, lineHeight: 1.7 } },
          '手机装好 DSH Phone 后，点 App 里的「扫一扫」，扫下面的二维码。',
          h('br'),
          '扫一次即可，之后打开 App 会自动连接。',
        ),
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
                  border: '1px dashed #3a3f48',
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
          { style: { marginTop: 14, display: 'flex', gap: 10, alignItems: 'center' } },
          h(
            'button',
            {
              onClick: refresh,
              style: {
                padding: '8px 16px',
                borderRadius: 9,
                border: '1px solid #3a3f48',
                background: '#23262c',
                color: '#e9ebef',
                fontSize: 13,
                cursor: 'pointer',
              },
            },
            '刷新二维码',
          ),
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
      )
    }

    function apply(ctx) {
      ctx.slots.inject('settings.plugins.tab', () =>
        ctx.slots.register(
          {
            name: 'settings.plugins.tab',
            id: 'dsh-phone-host',
            order: 60,
            label: () => '手机连接',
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
