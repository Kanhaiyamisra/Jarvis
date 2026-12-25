module.exports = {
  project: {
    ios: {},
    android: {},
  },
  dependencies: {
    '@invertase/react-native-apple-authentication': {
      platforms: {android: null},
    },
    'react-native-iap': {
      platforms: {android: null},
    },
    '@react-native-firebase/app': {
      platforms: {android: null},
    },
    '@react-native-firebase/app-check': {
      platforms: {android: null},
    },
  },
  assets: ['./src/assets/fonts'],
};
