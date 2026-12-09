import type { CapacitorConfig } from '@capacitor/cli';

const isSimple = process.env.VITE_APP_VARIANT === 'simple';

const config: CapacitorConfig = {
  appId: isSimple ? 'in.compactintelligence.app.decluttered' : 'in.compactintelligence.app',
  appName: 'Compact',
  webDir: isSimple ? 'dist-simple' : 'dist',
  android: {
    allowMixedContent: true,
  },
  plugins: {
    SystemBars: {
      insetsHandling: 'css',
    },
  },
};

export default config;
