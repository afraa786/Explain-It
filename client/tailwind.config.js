/** @type {import('tailwindcss').Config} */
export default {
  content: ['./index.html', './src/**/*.{js,ts,jsx,tsx}'],
  theme: {
    extend: {
      colors: {
        graphite: '#2f2d2e',
        mocha: '#41292c',
        plum: '#792359',
        fuchsia: '#d72483',
        strawberry: '#fd3e81',
        ink: '#1c1a1b',
      },
    },
  },
  plugins: [],
};
